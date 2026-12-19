package com.softstream.mcp.axelor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.softstream.mcp.config.AxelorProperties;
import java.io.IOException;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Unique point d'acces a l'API REST Axelor : session, CSRF, reconnexion, erreurs. */
@Component
public class AxelorClient {

  private final AxelorProperties config;
  private final ObjectMapper mapper;
  private CookieManager cookies;
  private HttpClient http;

  public AxelorClient(AxelorProperties config, ObjectMapper mapper) {
    this.config = config;
    this.mapper = mapper;
  }

  public JsonNode search(String model, String domain, Map<String, Object> context,
      List<String> fields, int limit, int offset) {
    Map<String, Object> data = new LinkedHashMap<>();
    if (domain != null && !domain.isBlank()) {
      data.put("_domain", domain);
      data.put("_domainContext", context);
    }
    return json("POST", "/ws/rest/" + model + "/search", Map.of(
        "fields", fields, "limit", limit, "offset", offset,
        "sortBy", List.of("-id"), "data", data));
  }

  /** Lit un enregistrement ; erreur s'il n'existe pas. */
  public JsonNode fetch(String model, long id, List<String> fields) {
    JsonNode record = json("POST", "/ws/rest/" + model + "/" + id + "/fetch",
        Map.of("fields", fields)).path("data").path(0);
    if (record.isMissingNode()) {
      throw new AxelorException("Enregistrement introuvable : " + simple(model) + " " + id);
    }
    return record;
  }

  public JsonNode create(String model, Map<String, Object> data) {
    return json("PUT", "/ws/rest/" + model, Map.of("data", data)).path("data").path(0);
  }

  /** data doit contenir "version" (verrou optimiste). */
  public JsonNode update(String model, long id, Map<String, Object> data) {
    return json("POST", "/ws/rest/" + model + "/" + id, Map.of("data", data)).path("data").path(0);
  }

  public void delete(String model, long id, int version) {
    json("DELETE", "/ws/rest/" + model + "/" + id + "?version=" + version, null);
  }

  public JsonNode attachments(String model, long id) {
    return json("GET", "/ws/dms/attachments/" + model + "/" + id, null).path("data");
  }

  public void attach(String model, long id, long metaFileId) {
    json("PUT", "/ws/dms/attachments/" + model + "/" + id,
        Map.of("records", List.of(Map.of("id", metaFileId))));
  }

  /** Televerse un fichier et retourne l'identifiant du MetaFile. */
  public long upload(String fileName, String contentType, byte[] bytes) {
    String body = send("POST", "/ws/files/upload",
        HttpRequest.BodyPublishers.ofByteArray(bytes),
        Map.of("Content-Type", "application/octet-stream",
            "X-File-Id", UUID.randomUUID().toString(),
            "X-File-Name", URLEncoder.encode(fileName, StandardCharsets.UTF_8).replace("+", "%20"),
            "X-File-Type", contentType,
            "X-File-Size", String.valueOf(bytes.length),
            "X-File-Offset", "0"));
    JsonNode root = parse(body);
    JsonNode id = root.has("id") ? root.path("id") : root.path("data").path("id");
    if (!id.isIntegralNumber()) {
      throw new AxelorException("MetaFile absent de la reponse de televersement.");
    }
    return id.longValue();
  }

  /** Execute une action Axelor (ex. impression) sur un enregistrement ; retourne la reponse JSON. */
  public JsonNode action(String action, String model, long id) {
    Map<String, Object> context = new LinkedHashMap<>();
    context.put("_model", model);
    context.put("id", id);
    context.put("_id", id);
    return json("POST", "/ws/action", Map.of(
        "model", model, "action", action, "data", Map.of("context", context)));
  }

  /** Telecharge un fichier genere par Axelor (lien relatif ou absolu) avec la session courante. */
  public synchronized byte[] download(String link) {
    String path = normalizeLink(link);
    try {
      if (http == null) login();
      HttpResponse<byte[]> response = rawGet(path);
      int status = response.statusCode();
      if (status == 401 || status == 403 || status == 302) {
        login();
        response = rawGet(path);
      }
      if (response.statusCode() >= 300) {
        throw new AxelorException("Axelor HTTP " + response.statusCode() + " sur GET " + path.split("\\?")[0]);
      }
      return response.body();
    } catch (IOException e) {
      throw new AxelorException("Axelor injoignable : " + e.getMessage());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new AxelorException("Appel Axelor interrompu.");
    }
  }

  private HttpResponse<byte[]> rawGet(String path) throws IOException, InterruptedException {
    HttpRequest.Builder request = request(path).GET();
    cookies.getCookieStore().getCookies().stream()
        .filter(c -> c.getName().equals("CSRF-TOKEN")).findFirst()
        .ifPresent(c -> request.header("X-CSRF-Token", c.getValue()));
    return http.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
  }

  private static String normalizeLink(String link) {
    String l = link.trim();
    if (l.startsWith("http://") || l.startsWith("https://")) {
      URI uri = URI.create(l);
      l = uri.getRawPath() + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery());
    }
    return l.startsWith("/") ? l : "/" + l;
  }

  private JsonNode json(String method, String path, Object payload) {
    try {
      var publisher = payload == null ? HttpRequest.BodyPublishers.noBody()
          : HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(payload));
      JsonNode root = parse(send(method, path, publisher,
          Map.of("Content-Type", "application/json", "Accept", "application/json")));
      // Axelor repond souvent HTTP 200 avec status != 0 en cas d'erreur
      if (root.path("status").asInt(0) != 0) {
        JsonNode data = root.path("data");
        throw new AxelorException("Axelor : " + data.path("message").asText(data.toString()));
      }
      return root;
    } catch (IOException e) {
      throw new AxelorException("Serialisation impossible : " + e.getMessage());
    }
  }

  private JsonNode parse(String body) {
    try {
      return mapper.readTree(body);
    } catch (IOException e) {
      throw new AxelorException("Reponse Axelor non JSON.");
    }
  }

  private synchronized String send(String method, String path,
      HttpRequest.BodyPublisher body, Map<String, String> headers) {
    try {
      if (http == null) login();
      HttpResponse<String> response = exchange(method, path, body, headers);
      int status = response.statusCode();
      if (status == 401 || status == 403 || status == 302) {
        login(); // session expiree
        response = exchange(method, path, body, headers);
      }
      if (response.statusCode() >= 300) {
        throw new AxelorException("Axelor HTTP " + response.statusCode() + " sur " + method + " " + path);
      }
      return response.body();
    } catch (IOException e) {
      throw new AxelorException("Axelor injoignable : " + e.getMessage());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new AxelorException("Appel Axelor interrompu.");
    }
  }

  private HttpResponse<String> exchange(String method, String path,
      HttpRequest.BodyPublisher body, Map<String, String> headers)
      throws IOException, InterruptedException {
    HttpRequest.Builder request = request(path).method(method, body);
    headers.forEach(request::header);
    cookies.getCookieStore().getCookies().stream()
        .filter(c -> c.getName().equals("CSRF-TOKEN")).findFirst()
        .ifPresent(c -> request.header("X-CSRF-Token", c.getValue()));
    return http.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
  }

  private void login() throws IOException, InterruptedException {
    cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
    HttpClient client = HttpClient.newBuilder().cookieHandler(cookies)
        .connectTimeout(Duration.ofSeconds(config.timeoutSeconds())).build();
    HttpRequest request = request("/callback").header("Content-Type", "application/json")
        .POST(HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(
            Map.of("username", config.username(), "password", config.password()))))
        .build();
    if (client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode() >= 300) {
      throw new AxelorException("Connexion Axelor refusee : verifier les identifiants.");
    }
    http = client;
  }

  private HttpRequest.Builder request(String path) {
    return HttpRequest.newBuilder(URI.create(config.baseUrl().replaceAll("/$", "") + path))
        .timeout(Duration.ofSeconds(config.timeoutSeconds()));
  }

  private static String simple(String model) {
    return model.substring(model.lastIndexOf('.') + 1);
  }
}
