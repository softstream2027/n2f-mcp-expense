package com.softstream.mcp.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.softstream.mcp.config.AxelorProperties;
import com.softstream.mcp.tools.Access;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Authentifie les identifiants Axelor puis emet un JWT d'employe a duree courte. */
@Service
public class AxelorLoginService {

  private static final String USER_MODEL = "com.axelor.auth.db.User";
  private static final String EMPLOYEE_MODEL = "com.axelor.apps.hr.db.Employee";
  private static final long TOKEN_TTL_SECONDS = 300;

  private final AxelorProperties axelor;
  private final ObjectMapper mapper;
  private final Access access;
  private final byte[] jwtSecret;
  private final String audience;

  public AxelorLoginService(
      AxelorProperties axelor,
      ObjectMapper mapper,
      Access access,
      @Value("${mcp.jwt-secret}") String jwtSecret,
      @Value("${mcp.jwt-audience:mcp-n2f}") String audience) {
    this.axelor = axelor;
    this.mapper = mapper;
    this.access = access;
    if (jwtSecret == null || jwtSecret.length() < 32) {
      throw new IllegalStateException("mcp.jwt-secret doit faire au moins 32 caracteres.");
    }
    this.jwtSecret = jwtSecret.getBytes(StandardCharsets.UTF_8);
    this.audience = audience;
  }

  public Token authenticate(String username, String password) {
    if (username == null || username.isBlank() || password == null || password.isBlank()) {
      throw new InvalidCredentialsException();
    }
    try {
      CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
      HttpClient client = HttpClient.newBuilder()
          .cookieHandler(cookies)
          .connectTimeout(Duration.ofSeconds(axelor.timeoutSeconds()))
          .build();
      String base = axelor.baseUrl().replaceAll("/$", "");
      byte[] login = mapper.writeValueAsBytes(Map.of("username", username, "password", password));
      HttpRequest loginRequest = HttpRequest.newBuilder(URI.create(base + "/callback"))
          .timeout(Duration.ofSeconds(axelor.timeoutSeconds()))
          .header("Content-Type", "application/json")
          .POST(HttpRequest.BodyPublishers.ofByteArray(login))
          .build();
      HttpResponse<Void> response = client.send(loginRequest, HttpResponse.BodyHandlers.discarding());
      if (response.statusCode() < 200 || response.statusCode() >= 300 || cookies.getCookieStore().getCookies().isEmpty()) {
        throw new InvalidCredentialsException();
      }

      // Le code Axelor identifie le compte utilise pour le login. On refuse toute resolution absente ou ambigue.
      JsonNode users = search(client, base, USER_MODEL, "self.code = :code", Map.of("code", username), List.of("id"));
      if (users.size() != 1) {
        throw new InvalidCredentialsException();
      }
      long userId = users.get(0).path("id").asLong(0);
      if (userId <= 0) {
        throw new InvalidCredentialsException();
      }
      JsonNode employees = search(client, base, EMPLOYEE_MODEL, "self.user.id = :uid", Map.of("uid", userId), List.of("id"));
      if (employees.size() != 1) {
        throw new InvalidCredentialsException();
      }
      long employeeId = employees.get(0).path("id").asLong(0);
      if (employeeId <= 0) {
        throw new InvalidCredentialsException();
      }
      access.authorizeEmployee(employeeId);
      return new Token(sign(username, employeeId), TOKEN_TTL_SECONDS);
    } catch (InvalidCredentialsException e) {
      throw e;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new InvalidCredentialsException();
    } catch (Exception e) {
      // Ne pas inclure les identifiants ni la reponse Axelor dans les journaux ou la reponse HTTP.
      throw new InvalidCredentialsException();
    }
  }

  private JsonNode search(HttpClient client, String base, String model, String domain,
      Map<String, Object> context, List<String> fields) throws Exception {
    Map<String, Object> data = Map.of("_domain", domain, "_domainContext", context);
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("fields", fields);
    payload.put("limit", 2);
    payload.put("offset", 0);
    payload.put("data", data);
    HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(base + "/ws/rest/" + model + "/search"))
        .timeout(Duration.ofSeconds(axelor.timeoutSeconds()))
        .header("Content-Type", "application/json")
        .header("Accept", "application/json");
    cookiesCsrf(request, client);
    HttpResponse<String> response = client.send(
        request.POST(HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(payload))).build(),
        HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    if (response.statusCode() < 200 || response.statusCode() >= 300) {
      throw new InvalidCredentialsException();
    }
    JsonNode root = mapper.readTree(response.body());
    if (root.path("status").asInt(0) != 0 || !root.path("data").isArray()) {
      throw new InvalidCredentialsException();
    }
    return root.path("data");
  }

  private static void cookiesCsrf(HttpRequest.Builder request, HttpClient client) {
    client.cookieHandler().ifPresent(handler -> {
      if (handler instanceof CookieManager cookies) {
        cookies.getCookieStore().getCookies().stream()
            .filter(cookie -> cookie.getName().equals("CSRF-TOKEN"))
            .findFirst().ifPresent(cookie -> request.header("X-CSRF-Token", cookie.getValue()));
      }
    });
  }

  private String sign(String username, long employeeId) throws Exception {
    Instant now = Instant.now();
    String header = encode(mapper.writeValueAsBytes(Map.of("alg", "HS256", "typ", "JWT")));
    Map<String, Object> claims = new LinkedHashMap<>();
    claims.put("iss", "n2f-mcp");
    claims.put("sub", username);
    claims.put("aud", List.of(audience));
    claims.put("iat", now.getEpochSecond());
    claims.put("exp", now.plusSeconds(TOKEN_TTL_SECONDS).getEpochSecond());
    claims.put("employeeId", employeeId);
    String payload = encode(mapper.writeValueAsBytes(claims));
    String content = header + "." + payload;
    Mac mac = Mac.getInstance("HmacSHA256");
    mac.init(new SecretKeySpec(jwtSecret, "HmacSHA256"));
    return content + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(
        mac.doFinal(content.getBytes(StandardCharsets.US_ASCII)));
  }

  private static String encode(byte[] bytes) {
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }

  public record Token(String accessToken, long expiresIn) {}

  public static final class InvalidCredentialsException extends RuntimeException {
    public InvalidCredentialsException() {
      super("Identifiants Axelor invalides ou compte sans acces N2F.");
    }
  }
}