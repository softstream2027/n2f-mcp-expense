package com.softstream.mcp.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Exige "Authorization: Bearer <cle>" sur tout sauf /actuator/health. */
@Component
public class ApiKeyFilter extends OncePerRequestFilter {

  private final String apiKey;

  public ApiKeyFilter(@Value("${mcp.api-key:}") String apiKey,
      @Value("${server.address:127.0.0.1}") String address) {
    if (apiKey.isBlank() && !"127.0.0.1".equals(address) && !"localhost".equals(address)) {
      throw new IllegalStateException("MCP_API_KEY obligatoire si le serveur est expose sur le reseau.");
    }
    this.apiKey = apiKey;
  }

  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    return apiKey.isBlank() || request.getRequestURI().equals("/actuator/health");
  }

  @Override
  protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
      FilterChain chain) throws ServletException, IOException {
    String header = request.getHeader("Authorization");
    byte[] expected = ("Bearer " + apiKey).getBytes(StandardCharsets.UTF_8);
    if (header == null || !MessageDigest.isEqual(expected, header.getBytes(StandardCharsets.UTF_8))) {
      response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
      return;
    }
    chain.doFilter(request, response);
  }
}
