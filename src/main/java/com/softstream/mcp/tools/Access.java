package com.softstream.mcp.tools;

import static com.softstream.mcp.tools.ToolSupport.employeeIdFrom;
import static com.softstream.mcp.tools.ToolSupport.inList;

import com.fasterxml.jackson.databind.JsonNode;
import com.softstream.mcp.axelor.AxelorClient;
import com.softstream.mcp.axelor.AxelorException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springaicommunity.mcp.context.McpMeta;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;

/**
 * Qui appelle, avec quel role, dans quelle societe, pour quelle equipe.
 * Identite : claim employeeId du JWT VERIFIE (jamais le LLM). _meta n'est accepte que si
 * mcp.allow-meta-identity=true (dev local). Role/societe/equipe : recalcules depuis Axelor (cache 30 s).
 * Fail-closed : sans identite ou sans role n2f, rien ne repond. Chaque appel est journalise (logger "audit").
 */
@Component
public class Access {

  /** n2f manager : soi + equipe. n2f user : soi seulement. */
  public record Caller(long userId, long employeeId, long companyId, boolean manager, Set<Long> scope) {
    public Caller {
      scope = Set.copyOf(scope);
    }

    boolean canRead(long empId) {
      return empId != 0 && scope.contains(empId);
    }
  }

  static final String ROLE_MANAGER = "n2f manager";
  static final String ROLE_USER = "n2f user";
  private static final String EMPLOYEE = "com.axelor.apps.hr.db.Employee";
  private static final String USER = "com.axelor.auth.db.User";
  private static final long TTL_MS = 30_000;
  private static final int MAX_DEPTH = 3;
  private static final Logger AUDIT = LoggerFactory.getLogger("audit");

  private record Cached(Caller caller, long at) {}

  private final Map<Long, Cached> cache = new ConcurrentHashMap<>();
  private final AxelorClient axelor;
  private final boolean allowMeta;

  public Access(AxelorClient axelor, @Value("${mcp.allow-meta-identity:false}") boolean allowMeta) {
    this.axelor = axelor;
    this.allowMeta = allowMeta;
  }

  public Caller current(String tool, McpMeta meta) {
    try {
      Object claim = null;
      Authentication auth = SecurityContextHolder.getContext().getAuthentication();
      if (auth instanceof JwtAuthenticationToken jwt) {
        claim = jwt.getToken().getClaim("employeeId");
      } else if (allowMeta && meta != null) {
        claim = meta.get("employeeId");
      }
      Caller c = resolve(employeeIdFrom(claim));
      AUDIT.info("tool={} employee={} user={} manager={}", tool, c.employeeId(), c.userId(), c.manager());
      return c;
    } catch (RuntimeException e) {
      AUDIT.warn("tool={} REFUSE : {}", tool, e.getMessage());
      throw e;
    }
  }

  Caller resolve(long employeeId) {
    long now = System.currentTimeMillis();
    Cached hit = cache.get(employeeId);
    if (hit != null && now - hit.at() < TTL_MS) return hit.caller();
    Caller fresh = load(employeeId);
    cache.put(employeeId, new Cached(fresh, now));
    return fresh;
  }

  private Caller load(long employeeId) {
    JsonNode emp = fetchOrDenied(EMPLOYEE, employeeId, List.of("id", "user"));
    long userId = emp.path("user").path("id").asLong(0);
    if (userId == 0) throw denied();

    JsonNode user = fetchOrDenied(USER, userId, List.of("id", "blocked", "activeCompany"));
    if (user.path("blocked").asBoolean(false)) throw denied();
    long companyId = user.path("activeCompany").path("id").asLong(0);
    if (companyId == 0) throw denied();

    boolean manager = hasRole(userId, ROLE_MANAGER);
    if (!manager && !hasRole(userId, ROLE_USER)) throw denied();

    Set<Long> scope = new LinkedHashSet<>();
    scope.add(employeeId);
    if (manager) scope.addAll(reports(userId, companyId));
    return new Caller(userId, employeeId, companyId, manager, scope);
  }

  /** Role direct OU via le groupe : deux requetes (evite les jointures internes d'un OR sur collections). */
  private boolean hasRole(long userId, String role) {
    Map<String, Object> ctx = Map.of("uid", userId, "r", role);
    return found("self.id = :uid AND self.roles.name = :r", ctx)
        || found("self.id = :uid AND self.group.roles.name = :r", ctx);
  }

  private boolean found(String domain, Map<String, Object> ctx) {
    return axelor.search(USER, domain, ctx, List.of("id"), 1, 0).path("data").size() > 0;
  }

  /** Subordonnes directs et indirects (3 niveaux), meme societe. */
  private Set<Long> reports(long managerUserId, long companyId) {
    Set<Long> found = new LinkedHashSet<>();
    List<Long> level = List.of(managerUserId);
    for (int depth = 0; depth < MAX_DEPTH && !level.isEmpty(); depth++) {
      JsonNode res = axelor.search(EMPLOYEE,
          "self.managerUser.id IN (" + inList(level) + ") AND self.user.activeCompany.id = :cid",
          Map.of("cid", companyId), List.of("id", "user"), 100, 0);
      List<Long> next = new ArrayList<>();
      for (JsonNode e : res.path("data")) {
        long userId = e.path("user").path("id").asLong(0);
        if (found.add(e.path("id").asLong()) && userId != 0) next.add(userId);
      }
      level = next;
    }
    return found;
  }

  private JsonNode fetchOrDenied(String model, long id, List<String> fields) {
    try {
      return axelor.fetch(model, id, fields);
    } catch (AxelorException e) {
      if (ToolSupport.isNotFound(e)) throw denied();
      throw e;
    }
  }

  private static IllegalStateException denied() {
    return new IllegalStateException("Acces refuse : aucun role n2f valide.");
  }
}
