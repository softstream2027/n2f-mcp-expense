package com.softstream.mcp.axelor;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/** Appels REST vers Axelor avec la session de l'utilisateur : Axelor applique ses propres permissions. */
@Component
public class AxelorClient {

  private static final Logger log = LoggerFactory.getLogger(AxelorClient.class);
  private static final ParameterizedTypeReference<Map<String, Object>> MAP = new ParameterizedTypeReference<>() {};

  public record Page(long total, List<Map<String, Object>> data) {}

  private final RestClient rest;

  public AxelorClient(RestClient.Builder builder, @Value("${axelor.base-url}") String baseUrl) {
    this.rest = builder.baseUrl(baseUrl).build();
  }

  @SuppressWarnings("unchecked")
  public Page search(UserCtx u, String model, String domain, Map<String, Object> domainContext,
                     List<String> fields, int limit, List<String> sortBy) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("offset", 0);
    body.put("limit", limit);
    body.put("fields", fields);
    if (sortBy != null && !sortBy.isEmpty()) {
      body.put("sortBy", sortBy);
    }
    body.put("data", Map.of("_domain", domain, "_domainContext", domainContext));

    Map<String, Object> res = postJson(u, "/ws/rest/{model}/search", body, model);
    if (!(res.get("total") instanceof Number total)) {
      throw new IllegalStateException("Réponse Axelor inattendue");
    }
    Object data = res.get("data");
    List<Map<String, Object>> rows = data instanceof List<?> ? (List<Map<String, Object>>) data : List.of();
    return new Page(total.longValue(), rows);
  }

  /** POST JSON ; lève IllegalStateException (message sans URL ni cookie) si Axelor refuse. */
  public Map<String, Object> postJson(UserCtx u, String uri, Object body, Object... uriVars) {
    try {
      Map<String, Object> res = rest.post()
          .uri(uri, uriVars)
          .headers(h -> auth(h, u))
          .contentType(MediaType.APPLICATION_JSON)
          .body(body)
          .retrieve()
          .body(MAP);
      return checked(res);
    } catch (RestClientResponseException e) {
      throw failure(uri, e);
    }
  }

  /** Téléversement d'un fichier (MetaFile) via /ws/files/upload. */
  public Map<String, Object> upload(UserCtx u, String filename, String mime, byte[] content) {
    try {
      Map<String, Object> res = rest.post()
          .uri("/ws/files/upload")
          .headers(h -> auth(h, u))
          .header("X-File-Name", filename)
          .header("X-File-Offset", "0")
          .header("X-File-Type", mime)
          .header("X-File-Size", String.valueOf(content.length))
          .contentType(MediaType.APPLICATION_OCTET_STREAM)
          .body(content)
          .retrieve()
          .body(MAP);
      return res == null ? Map.of() : res;
    } catch (RestClientResponseException e) {
      throw failure("/ws/files/upload", e);
    }
  }

  private static void auth(HttpHeaders h, UserCtx u) {
    h.add(HttpHeaders.COOKIE, "JSESSIONID=" + u.jsessionId() + "; CSRF-TOKEN=" + u.csrf());
    h.add("X-CSRF-Token", u.csrf());
  }

  private static Map<String, Object> checked(Map<String, Object> res) {
    if (res == null) throw new IllegalStateException("Réponse Axelor vide");
    if (res.get("status") instanceof Number s && s.intValue() != 0) {
      throw new IllegalStateException("Axelor a refusé la requête");
    }
    return res;
  }

  private static IllegalStateException failure(String uri, RestClientResponseException e) {
    // Détail dans le log du serveur uniquement (utile pour diagnostiquer un champ refusé), jamais vers le client.
    String body = e.getResponseBodyAsString().replaceAll("\\s+", " ");
    log.warn("Axelor {} -> HTTP {} : {}", uri, e.getStatusCode().value(),
        body.length() > 300 ? body.substring(0, 300) + "…" : body);
    return new IllegalStateException("Axelor a répondu avec le code " + e.getStatusCode().value());
  }
}
