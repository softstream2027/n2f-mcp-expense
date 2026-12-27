package com.softstream.mcp.expense;

import com.softstream.mcp.axelor.UserCtx;
import com.softstream.mcp.expense.ExpenseDraftService.DraftRequest;
import com.softstream.mcp.expense.ExpenseDraftService.DraftResult;
import com.softstream.mcp.expense.ExpenseDraftService.Product;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * API interne, réservée à l'agent (clé X-Internal-Key vérifiée par InternalKeyFilter).
 * Hors du protocole MCP : seules des actions confirmées par l'utilisateur passent ici.
 */
@RestController
@RequestMapping("/internal")
public class InternalExpenseController {

  private static final long MAX_FILE = 10L * 1024 * 1024;

  private final ExpenseDraftService service;

  public InternalExpenseController(ExpenseDraftService service) {
    this.service = service;
  }

  @GetMapping("/expense-products")
  public List<Product> products(
      @RequestHeader("X-User-Id") long userId,
      @RequestHeader("X-Axelor-Session") String session,
      @RequestHeader(name = "X-Axelor-Csrf", defaultValue = "") String csrf) {
    return service.products(new UserCtx(userId, session, csrf));
  }

  @PostMapping(path = "/expenses/draft", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public DraftResult draft(
      @RequestHeader("X-User-Id") long userId,
      @RequestHeader("X-Axelor-Session") String session,
      @RequestHeader(name = "X-Axelor-Csrf", defaultValue = "") String csrf,
      @RequestPart("draft") DraftRequest draft,
      @RequestPart(name = "file", required = false) MultipartFile file) throws IOException {
    byte[] bytes = null;
    String mime = "image/jpeg";
    if (file != null && !file.isEmpty()) {
      if (file.getSize() > MAX_FILE) throw new IllegalArgumentException("Fichier trop volumineux");
      bytes = file.getBytes();
      String type = file.getContentType();
      if (type != null && (type.startsWith("image/") || type.equals("application/pdf"))) mime = type;
    }
    return service.createDraft(new UserCtx(userId, session, csrf), draft, bytes, mime);
  }

  @ExceptionHandler(IllegalArgumentException.class)
  ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException e) {
    return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("error", e.getMessage()));
  }

  @ExceptionHandler(IllegalStateException.class)
  ResponseEntity<Map<String, String>> upstream(IllegalStateException e) {
    return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(Map.of("error", e.getMessage()));
  }
}