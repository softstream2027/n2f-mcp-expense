package com.softstream.mcp.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.springframework.http.HttpStatus;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Endpoint de connexion Axelor : doit etre publie uniquement derriere TLS et une limitation de debit. */
@RestController
@RequestMapping("/auth")
public class AxelorLoginController {

  private static final int MAX_ATTEMPTS_PER_IP_PER_MINUTE = 30;
  private static final int MAX_ATTEMPTS_PER_ACCOUNT_PER_MINUTE = 5;
  private final AxelorLoginService login;
  private final ConcurrentMap<String, Deque<Long>> attempts = new ConcurrentHashMap<>();

  public AxelorLoginController(AxelorLoginService login) {
    this.login = login;
  }

  @PostMapping("/token")
  public ResponseEntity<AxelorLoginService.Token> token(
      @Valid @RequestBody LoginRequest request, HttpServletRequest servletRequest) {
    String ip = servletRequest.getRemoteAddr();
    if (!allow("ip:" + ip, MAX_ATTEMPTS_PER_IP_PER_MINUTE)
      || !allow("account:" + ip + ":" + usernameHash(request.username()), MAX_ATTEMPTS_PER_ACCOUNT_PER_MINUTE)) {
      throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Trop de tentatives. Reessayez plus tard.");
    }
    return ResponseEntity.ok()
      .cacheControl(CacheControl.noStore())
      .header("Pragma", "no-cache")
      .body(login.authenticate(request.username(), request.password()));
  }

  private boolean allow(String key, int maxAttempts) {
    long now = System.currentTimeMillis();
    Deque<Long> timestamps = attempts.computeIfAbsent(key, ignored -> new ArrayDeque<>());
    synchronized (timestamps) {
      while (!timestamps.isEmpty() && now - timestamps.peekFirst() >= 60_000) {
        timestamps.removeFirst();
      }
      if (timestamps.size() >= maxAttempts) {
        return false;
      }
      timestamps.addLast(now);
      return true;
    }
  }

  private static String usernameHash(String username) {
    try {
      byte[] digest = MessageDigest.getInstance("SHA-256").digest(username.getBytes(StandardCharsets.UTF_8));
      return java.util.HexFormat.of().formatHex(digest);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 indisponible.", e);
    }
  }

  @ExceptionHandler(AxelorLoginService.InvalidCredentialsException.class)
  ResponseEntity<Void> invalidCredentials() {
    return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
  }

  public record LoginRequest(
      @NotBlank @Size(max = 120) String username,
      @NotBlank @Size(max = 512) String password) {
    @Override
    public String toString() {
      return "LoginRequest[username=" + username + ", password=<redacted>]";
    }
  }
}