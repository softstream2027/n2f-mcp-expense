package com.softstream.mcp.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.softstream.mcp.axelor.AxelorClient;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * Traduit l'utilisateur Axelor (identite universelle de l'agent) en fiche employe pour les outils RH. D'autres modules
 * auront leur propre traduction (achats, etc.) : l'identite transmise reste toujours l'id utilisateur.
 */
@Component
public class EmployeeDirectory {

  static final String EMPLOYEE = "com.axelor.apps.hr.db.Employee";
  static final String NO_EMPLOYEE = "Aucune fiche employe n'est liee a cet utilisateur.";
  private static final Duration TTL = Duration.ofMinutes(10);

  public record Entry(long employeeId, String name) {}

  private record Cached(Entry entry, Instant at) {}

  private final AxelorClient axelor;
  private final Map<Long, Cached> cache = new ConcurrentHashMap<>();

  public EmployeeDirectory(AxelorClient axelor) {
    this.axelor = axelor;
  }

  public long employeeIdOf(long userId) {
    return resolve(userId).employeeId();
  }

  public Entry resolve(long userId) {
    Cached cached = cache.get(userId);
    if (cached != null && cached.at().plus(TTL).isAfter(Instant.now())) {
      return cached.entry();
    }
    JsonNode data = axelor.search(EMPLOYEE, "self.user.id = :userId", Map.of("userId", userId),
        List.of("id", "name"), 2, 0).path("data");
    int count = data.isArray() ? data.size() : 0;
    if (count == 0) {
      throw new IllegalStateException(NO_EMPLOYEE);
    }
    if (count > 1) {
      throw new IllegalStateException(
          "Plusieurs fiches employe sont liees a cet utilisateur : configuration a corriger.");
    }
    Entry entry = new Entry(data.get(0).path("id").asLong(), data.get(0).path("name").asText(""));
    cache.put(userId, new Cached(entry, Instant.now())); // les echecs ne sont jamais mis en cache
    return entry;
  }
}
