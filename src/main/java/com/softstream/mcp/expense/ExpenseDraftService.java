package com.softstream.mcp.expense;

import com.softstream.mcp.axelor.AxelorClient;
import com.softstream.mcp.axelor.UserCtx;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Écriture d'un brouillon de note de frais, déclenchée UNIQUEMENT par une confirmation humaine
 * (API interne REST). Ce n'est volontairement pas un tool MCP : le LLM ne peut pas écrire dans Axelor.
 */
@Service
public class ExpenseDraftService {

  private static final Logger log = LoggerFactory.getLogger(ExpenseDraftService.class);

  static final String EXPENSE = "com.axelor.apps.hr.db.Expense";
  static final String EMPLOYEE = "com.axelor.apps.hr.db.Employee";
  static final String PRODUCT = "com.axelor.apps.base.db.Product";
  static final String USER = "com.axelor.auth.db.User";

  public record Product(long id, String name) {}

  public record DraftRequest(LocalDate expenseDate, long productId, BigDecimal totalAmount,
                             BigDecimal totalTax, String merchant, String comments) {
    public DraftRequest {
      if (expenseDate == null || totalAmount == null) {
        throw new IllegalArgumentException("Date et montant obligatoires");
      }
      if (productId <= 0) throw new IllegalArgumentException("Catégorie invalide");
      if (totalAmount.signum() <= 0 || totalAmount.compareTo(new BigDecimal("100000")) > 0) {
        throw new IllegalArgumentException("Montant invalide");
      }
      if (totalTax == null) totalTax = BigDecimal.ZERO;
      if (totalTax.signum() < 0 || totalTax.compareTo(totalAmount) > 0) {
        throw new IllegalArgumentException("Montant de TVA invalide");
      }
      LocalDate today = LocalDate.now();
      if (expenseDate.isAfter(today.plusDays(1)) || expenseDate.isBefore(today.minusDays(400))) {
        throw new IllegalArgumentException("Date hors plage autorisée");
      }
      if (comments == null) comments = "";
      if (comments.length() > 300) comments = comments.substring(0, 300);
    }
  }

  public record DraftResult(boolean dryRun, Long expenseId, boolean justificationAttached,
                            Map<String, Object> payload, String message) {}

  private final AxelorClient client;
  private final boolean writeEnabled;
  private final String linesField;

  public ExpenseDraftService(
      AxelorClient client,
      @Value("${expense.write.enabled:true}") boolean writeEnabled,
      @Value("${expense.lines-field:generalExpenseLineList}") String linesField) {
    if (!linesField.matches("[A-Za-z][A-Za-z0-9]*")) {
      throw new IllegalArgumentException("expense.lines-field invalide : " + linesField);
    }
    this.client = client;
    this.writeEnabled = writeEnabled;
    this.linesField = linesField;
  }

  /** Produits "frais" (catégories de dépense) visibles par l'utilisateur. */
  public List<Product> products(UserCtx u) {
    var page = client.search(u, PRODUCT, "self.expense = true", Map.of(), List.of("id", "name"), 100, List.of("name"));
    List<Product> out = new ArrayList<>();
    for (Map<String, Object> row : page.data()) {
      if (row.get("id") instanceof Number id && row.get("name") != null) {
        out.add(new Product(id.longValue(), row.get("name").toString()));
      }
    }
    return out;
  }

  public DraftResult createDraft(UserCtx u, DraftRequest r, byte[] file, String mime) {
    long employeeId = firstId(
        client.search(u, EMPLOYEE, "self.user.id = :uid", Map.of("uid", u.userId()), List.of("id"), 1, null).data(),
        "Aucun employé n'est lié à votre compte Axelor.");
    long companyId = activeCompanyId(u);

    if (!writeEnabled) {
      return new DraftResult(true, null, false, expense(employeeId, companyId, line(r, employeeId, null)),
          "Mode test : rien n'a été écrit dans Axelor. La requête de création a seulement été préparée.");
    }

    Long fileId = null;
    if (file != null && file.length > 0) {
      try {
        fileId = idOf(client.upload(u, "justificatif-" + r.expenseDate() + extension(mime), mime, file));
      } catch (IllegalStateException e) {
        log.warn("Téléversement du justificatif refusé : {}", e.getMessage());
      }
    }

    // Une seule requête, comme le formulaire Axelor : la ligne est imbriquée dans la liste de la note
    // et Axelor renseigne lui-même la relation inverse.
    Map<?, ?> created = firstRecord(client.postJson(u, "/ws/rest/{model}",
        Map.of("data", expense(employeeId, companyId, line(r, employeeId, fileId))), EXPENSE));
    Long expenseId = created == null ? null : idOf(created);
    if (expenseId == null) throw new IllegalStateException("Axelor n'a pas renvoyé l'identifiant de la note");

    // Axelor ignore sans erreur un champ inconnu : on vérifie que la ligne est réellement rattachée.
    if (!hasLines(u, expenseId)) {
      throw new IllegalStateException(cleanupEmptyExpense(u, expenseId, created.get("version"),
          "La ligne n'a pas été rattachée à la note (liste « " + linesField + " »). "));
    }

    boolean attached = fileId != null;
    String msg = "Brouillon de note de frais n°" + expenseId + " créé dans Axelor avec 1 ligne."
        + (attached ? "" : " Le justificatif n'a pas pu être joint : ajoutez-le manuellement.");
    return new DraftResult(false, expenseId, attached, null, msg);
  }

  /** Domaine JPQL : échoue (donc false) si le champ de liste n'existe pas dans cette version d'Axelor. */
  private boolean hasLines(UserCtx u, long expenseId) {
    try {
      return client.search(u, EXPENSE, "self.id = :id AND size(self." + linesField + ") > 0",
          Map.of("id", expenseId), List.of("id"), 1, null).total() > 0;
    } catch (RuntimeException e) {
      log.warn("Vérification de la ligne impossible (champ '{}' ?) : {}", linesField, e.getMessage());
      return false;
    }
  }

  private String cleanupEmptyExpense(UserCtx u, long expenseId, Object version, String reason) {
    try {
      Map<String, Object> rec = new LinkedHashMap<>();
      rec.put("id", expenseId);
      if (version != null) rec.put("version", version);
      client.postJson(u, "/ws/rest/{model}/removeAll", Map.of("records", List.of(rec)), EXPENSE);
      return reason + "La note vide n°" + expenseId + " a été supprimée.";
    } catch (RuntimeException e) {
      log.warn("Suppression de la note vide {} impossible : {}", expenseId, e.getMessage());
      return reason + "La note vide n°" + expenseId + " est restée dans Axelor : supprimez-la manuellement.";
    }
  }

  private static Map<String, Object> line(DraftRequest r, long employeeId, Long fileId) {
    BigDecimal total = r.totalAmount().setScale(2, RoundingMode.HALF_UP);
    BigDecimal tax = r.totalTax().setScale(2, RoundingMode.HALF_UP);
    Map<String, Object> line = new LinkedHashMap<>();
    line.put("expenseDate", r.expenseDate().toString());
    line.put("expenseProduct", Map.of("id", r.productId()));
    line.put("totalAmount", total);
    line.put("totalTax", tax);
    line.put("untaxedAmount", total.subtract(tax));
    line.put("comments", (r.merchant() == null || r.merchant().isBlank() ? "" : r.merchant() + " - ") + r.comments());
    line.put("employee", Map.of("id", employeeId));
    if (fileId != null) line.put("justificationMetaFile", Map.of("id", fileId));
    return line;
  }

  private Map<String, Object> expense(long employeeId, long companyId, Map<String, Object> line) {
    Map<String, Object> e = new LinkedHashMap<>();
    e.put("employee", Map.of("id", employeeId));
    e.put("company", Map.of("id", companyId));
    e.put("statusSelect", 1); // brouillon
    e.put(linesField, List.of(line));
    return e;
  }

  private static Map<?, ?> firstRecord(Map<String, Object> res) {
    return res.get("data") instanceof List<?> l && !l.isEmpty() && l.get(0) instanceof Map<?, ?> m ? m : null;
  }

  private long activeCompanyId(UserCtx u) {
    var rows = client.search(u, USER, "self.id = :uid", Map.of("uid", u.userId()),
        List.of("id", "activeCompany"), 1, null).data();
    if (!rows.isEmpty() && rows.get(0).get("activeCompany") instanceof Map<?, ?> c && idOf(c) != null) {
      return idOf(c);
    }
    throw new IllegalStateException("Aucune société active n'est définie sur votre compte Axelor.");
  }

  private static long firstId(List<Map<String, Object>> rows, String error) {
    if (rows.isEmpty() || idOf(rows.get(0)) == null) throw new IllegalStateException(error);
    return idOf(rows.get(0));
  }

  /** Extrait un id, que la réponse soit {id:..} ou {data:{id:..}} / {data:[{id:..}]}. */
  static Long idOf(Map<?, ?> m) {
    if (m.get("id") instanceof Number n) return n.longValue();
    Object d = m.get("data");
    if (d instanceof Map<?, ?> dm) return idOf(dm);
    if (d instanceof List<?> l && !l.isEmpty() && l.get(0) instanceof Map<?, ?> first) return idOf(first);
    return null;
  }

  private static String extension(String mime) {
    return switch (mime) {
      case "image/png" -> ".png";
      case "image/webp" -> ".webp";
      default -> ".jpg";
    };
  }
}
