package com.softstream.mcp.axelor;

import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** Périmètre de l'utilisateur dans Axelor : société active et sa devise (relues à chaque appel, elles peuvent changer). */
@Service
public class UserScopeService {

  private static final Logger log = LoggerFactory.getLogger(UserScopeService.class);

  static final String USER = "com.axelor.auth.db.User";
  static final String COMPANY = "com.axelor.apps.base.db.Company";

  public record Company(long id, Long currencyId) {}

  private final AxelorClient client;

  public UserScopeService(AxelorClient client) {
    this.client = client;
  }

  public long activeCompanyId(UserCtx u) {
    var rows = client.search(u, USER, "self.id = :uid", Map.of("uid", u.userId()),
        List.of("id", "activeCompany"), 1, null).data();
    Long id = rows.isEmpty() ? null : refId(rows.get(0).get("activeCompany"));
    if (id == null) {
      throw new IllegalStateException("Aucune société active n'est définie sur votre compte Axelor.");
    }
    return id;
  }

  public Company activeCompany(UserCtx u) {
    long id = activeCompanyId(u);
    Long currency = null;
    try {
      var rows = client.search(u, COMPANY, "self.id = :cid", Map.of("cid", id), List.of("id", "currency"), 1, null).data();
      if (!rows.isEmpty()) currency = refId(rows.get(0).get("currency"));
    } catch (RuntimeException e) {
      log.warn("Devise de la société {} introuvable : {}", id, e.getMessage());
    }
    return new Company(id, currency);
  }

  /** Id d'une relation many-to-one renvoyée par Axelor ({"id": 3, ...}). */
  static Long refId(Object o) {
    return o instanceof Map<?, ?> m && m.get("id") instanceof Number n ? n.longValue() : null;
  }
}
