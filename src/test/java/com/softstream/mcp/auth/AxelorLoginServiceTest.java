package com.softstream.mcp.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.softstream.mcp.config.AxelorProperties;
import com.softstream.mcp.tools.Access;
import com.softstream.mcp.tools.Access.Caller;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

class AxelorLoginServiceTest {

  private static final String SECRET = "0123456789abcdef0123456789abcdef";
  private HttpServer server;

  @BeforeEach
  void startAxelorStub() throws Exception {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/callback", exchange -> {
      exchange.getResponseHeaders().add("Set-Cookie", "JSESSIONID=test-session; Path=/");
      respond(exchange, 200, "{}");
    });
    server.createContext("/ws/rest/com.axelor.auth.db.User/search", exchange ->
        respond(exchange, 200, "{\"status\":0,\"data\":[{\"id\":42}]}"));
    server.createContext("/ws/rest/com.axelor.apps.hr.db.Employee/search", exchange ->
        respond(exchange, 200, "{\"status\":0,\"data\":[{\"id\":73}]}"));
    server.start();
  }

  @AfterEach
  void stopAxelorStub() {
    if (server != null) server.stop(0);
  }

  @Test
  void authenticatesAndIssuesShortLivedEmployeeJwt() {
    Access access = mock(Access.class);
    org.mockito.Mockito.when(access.authorizeEmployee(73L))
        .thenReturn(new Caller(42L, 73L, 1L, false, Set.of(73L)));
    AxelorLoginService service = new AxelorLoginService(
        new AxelorProperties("http://127.0.0.1:" + server.getAddress().getPort(), "service", "secret", 5),
        new ObjectMapper(), access, SECRET, "mcp-n2f");

    AxelorLoginService.Token result = service.authenticate("employee.code", "password");

    JwtDecoder decoder = NimbusJwtDecoder.withSecretKey(
            new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"))
        .macAlgorithm(MacAlgorithm.HS256)
        .build();
    var jwt = decoder.decode(result.accessToken());
    assertEquals(73L, ((Number) jwt.getClaim("employeeId")).longValue());
    assertEquals("employee.code", jwt.getSubject());
    assertEquals("mcp-n2f", jwt.getAudience().get(0));
    assertEquals(300L, result.expiresIn());
  }

  private static void respond(com.sun.net.httpserver.HttpExchange exchange, int status, String body)
      throws java.io.IOException {
    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().add("Content-Type", "application/json");
    exchange.sendResponseHeaders(status, bytes.length);
    try (var output = exchange.getResponseBody()) {
      output.write(bytes);
    }
  }
}