package com.softstream.mcp.axelor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.softstream.mcp.config.AxelorProperties;
import java.io.IOException;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Acces Axelor en LECTURE SEULE : aucune methode create/update/delete/upload. Seule exception : expensePdf, qui ne peut
 * executer QUE l'action d'impression configuree (axelor.expense-print-action) sur le modele Expense.
 * (search et fetch sont des POST cote Axelor, mais ne modifient rien.) Un test verifie la liste des methodes publiques.
 */
@Component
public class AxelorClient {

  private static final Logger LOG = LoggerFactory.getLogger(AxelorClient.class);
  private static final int MAX_LIMIT = 100;
  private static final int MAX_PDF_BYTES = 10 * 1024 * 1024;
  private static final String EXPENSE_MODEL = "com.axelor.apps.hr.db.Expense";

  private final AxelorProperties config;
  private final ObjectMapper mapper;
  private final String printAction;
  private CookieManager cookies;
  private HttpClient http;

  public AxelorClient(AxelorProperties config, ObjectMapper mapper,
      @Value("${axelor.expense-print-action:}") String printAction) {
    this.config = config;
    this.mapper = mapper;
    this.printAction = printAction;
  }

  public JsonNode search(String model, String domain, Map<String, Object> context,
      List<String> fields, int limit, int offset) {
    Map<String, Object> data = new LinkedHashMap<>();
    if (domain != null && !domain.isBlank()) {
      data.put("_domain", domain);
      data.put("_domainContext", context);
    }
    return json("POST", "/ws/rest/" + model + "/search", Map.of(
        "fields", fields, "limit", Math.min(Math.max(limit, 1), MAX_LIMIT), "offset", Math.max(offset, 0),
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

  /** Liste (metadonnees) des justificatifs d'une ligne. */
  public JsonNode attachments(String model, long id) {
    return json("GET", "/ws/dms/attachments/" + model + "/" + id, null).path("data");
  }

  /**
   * PDF d'une note (rapport Axelor). L'action vient UNIQUEMENT de la configuration, jamais d'un appelant.
   * Le controle de perimetre (qui a le droit de voir cette note) est fait par l'appelant avant cet appel.
   */
  public byte[] expensePdf(long expenseId) {
    if (printAction == null || printAction.isBlank()) {
      throw new AxelorException("AXELOR_EXPENSE_PRINT_ACTION n'est pas configure.");
    }
    JsonNode response = json("POST", "/ws/action", Map.of(
        "model", EXPENSE_MODEL, "action", printAction.trim(),
        "data", Map.of("context", Map.of("_model", EXPENSE_MODEL, "id", expenseId))));
    String link = reportLink(response);
    if (link == null) {
      LOG.warn("Aucun lien de rapport dans la reponse Axelor : {}", abbreviate(response.toString()));
      throw new AxelorException("Lien du rapport introuvable dans la reponse Axelor.");
    }
    byte[] pdf = download(link);
    boolean isPdf = pdf.length > 4 && pdf[0] == '%' && pdf[1] == 'P' && pdf[2] == 'D' && pdf[3] == 'F';
    if (!isPdf) {
      LOG.warn("Le fichier telecharge n'est pas un PDF (lien : {})", abbreviate(link));
      throw new AxelorException("Le fichier genere par Axelor n'est pas un PDF.");
    }
    if (pdf.length > MAX_PDF_BYTES) {
      throw new AxelorException("PDF trop volumineux (10 Mo maximum).");
    }
    return pdf;
  }

  /** Meilleur candidat de lien dans la reponse (action html : view.views[].name), par ordre de priorite. */
  static String reportLink(JsonNode node) {
    List<String> texts = new ArrayList<>();
    collect(node, texts);
    for (String marker : List.of("files/report", "/content/download", "download")) {
      for (String s : texts) {
        if (s.contains(marker)) return s;
      }
    }
    for (String s : texts) {
      if (s.toLowerCase().contains(".pdf") && (s.contains("/") || s.contains("?"))) return s;
    }
    return null;
  }

  private static void collect(JsonNode node, List<String> out) {
    if (node == null) return;
    if (node.isTextual()) {
      out.add(node.asText());
      return;
    }
    for (JsonNode child : node) collect(child, out);
  }

  /** Telecharge un fichier genere par Axelor : seul le chemin du lien est garde, l'hote est toujours celui d'Axelor. */
  private synchronized byte[] download(String link) {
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
      LOG.warn("Axelor injoignable : {}", e.getMessage());
      throw new AxelorException("Axelor injoignable.");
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

  private static String abbreviate(String s) {
    return s.length() > 400 ? s.substring(0, 400) + "..." : s;
  }

  private JsonNode json(String method, String path, Object payload) {
    try {
      var publisher = payload == null ? HttpRequest.BodyPublishers.noBody()
          : HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(payload));
      JsonNode root = parse(send(method, path, publisher));
      // Axelor repond souvent HTTP 200 avec status != 0 en cas d'erreur
      if (root.path("status").asInt(0) != 0) {
        JsonNode data = root.path("data");
        LOG.warn("Axelor erreur sur {} {} : {}", method, path, data); // detail complet : logs uniquement
        String msg = data.path("message").asText("operation refusee");
        throw new AxelorException("Axelor : " + (msg.length() > 200 ? msg.substring(0, 200) : msg));
      }
      return root;
    } catch (IOException e) {
      throw new AxelorException("Serialisation impossible.");
    }
  }

  private JsonNode parse(String body) {
    try {
      return mapper.readTree(body);
    } catch (IOException e) {
      throw new AxelorException("Reponse Axelor non JSON.");
    }
  }

  private synchronized String send(String method, String path, HttpRequest.BodyPublisher body) {
    try {
      if (http == null) login();
      HttpResponse<String> response = exchange(method, path, body);
      int status = response.statusCode();
      if (status == 401 || status == 403 || status == 302) {
        login(); // session expiree
        response = exchange(method, path, body);
      }
      if (response.statusCode() >= 300) {
        throw new AxelorException("Axelor HTTP " + response.statusCode() + " sur " + method + " " + path);
      }
      return response.body();
    } catch (IOException e) {
      LOG.warn("Axelor injoignable : {}", e.getMessage());
      throw new AxelorException("Axelor injoignable.");
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new AxelorException("Appel Axelor interrompu.");
    }
  }

  private HttpResponse<String> exchange(String method, String path, HttpRequest.BodyPublisher body)
      throws IOException, InterruptedException {
    HttpRequest.Builder request = request(path).method(method, body)
        .header("Content-Type", "application/json").header("Accept", "application/json");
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
