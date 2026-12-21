package com.softstream.mcp.expense;

import com.softstream.mcp.axelor.AxelorClient;
import com.softstream.mcp.axelor.UserCtx;
import com.softstream.mcp.axelor.UserScopeService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class ExpenseService {

  static final String MODEL = "com.axelor.apps.hr.db.Expense";
  static final int MAX_ROWS = 500;

  /** Valeurs de Expense.statusSelect dans Axelor Open Suite (à vérifier sur votre instance). */
  public enum Status {
    DRAFT(1), WAITING_VALIDATION(2), VALIDATED(3), REFUSED(4), CANCELED(5);

    final int code;
    Status(int code) { this.code = code; }

    static Status ofCode(int code) {
      for (Status s : values()) if (s.code == code) return s;
      return null;
    }

    public static Status parse(String raw) {
      if (raw == null || raw.isBlank()) return null;
      String k = Normalizer.normalize(raw, Normalizer.Form.NFD).replaceAll("\\p{M}", "")
          .trim().toUpperCase(Locale.ROOT).replaceAll("[\\s-]+", "_");
      switch (k) {
        case "BROUILLON": return DRAFT;
        case "EN_ATTENTE", "ATTENTE", "A_VALIDER", "DEMANDEE": return WAITING_VALIDATION;
        case "VALIDEE", "VALIDE": return VALIDATED;
        case "REFUSEE", "REFUSE": return REFUSED;
        case "ANNULEE", "ANNULE": return CANCELED;
        default:
      }
      for (Status s : values()) if (s.name().equals(k)) return s;
      throw new IllegalArgumentException(
          "Statut inconnu : '" + raw + "'. Valeurs possibles : DRAFT, WAITING_VALIDATION, VALIDATED, REFUSED, CANCELED");
    }
  }

  public record AmountTotal(long count, BigDecimal totalInclTax, boolean truncated) {}
  public record ExpenseSummary(long id, String status, BigDecimal amountInclTax, String createdOn) {}
  public record ExpenseList(long total, List<ExpenseSummary> expenses) {}

  public record LineSummary(long id, String date, String category, BigDecimal amountInclTax,
                            BigDecimal tax, String comments) {}
  public record ExpenseDetails(long id, String status, BigDecimal amountInclTax, String createdOn,
                               List<LineSummary> lines) {}
  public record ExpenseDetailsList(long total, List<ExpenseDetails> expenses) {}

  static final String LINE_MODEL = "com.axelor.apps.hr.db.ExpenseLine";

  private final AxelorClient client;
  private final UserScopeService scope;
  private final String linesField;

  public ExpenseService(
      AxelorClient client,
      UserScopeService scope,
      @Value("${expense.lines-field:generalExpenseLineList}") String linesField) {
    if (!linesField.matches("[A-Za-z][A-Za-z0-9]*")) {
      throw new IllegalArgumentException("expense.lines-field invalide : " + linesField);
    }
    this.client = client;
    this.scope = scope;
    this.linesField = linesField;
  }

  public long count(UserCtx u, Status status) {
    long cid = scope.activeCompanyId(u);
    return client.search(u, MODEL, domain(status), ctx(u, status, cid), List.of("id"), 1, null).total();
  }

  /** Somme TTC calculée sur au plus MAX_ROWS notes ; `truncated` indique si le total est partiel. */
  public AmountTotal total(UserCtx u, Status status) {
    long cid = scope.activeCompanyId(u);
    var page = client.search(u, MODEL, domain(status), ctx(u, status, cid),
        List.of("id", "inTaxTotal"), MAX_ROWS, null);
    BigDecimal sum = BigDecimal.ZERO;
    for (Map<String, Object> row : page.data()) {
      sum = sum.add(decimal(row.get("inTaxTotal")));
    }
    return new AmountTotal(page.total(), sum.setScale(2, RoundingMode.HALF_UP), page.total() > page.data().size());
  }

  public ExpenseList recent(UserCtx u, int limit) {
    int n = Math.max(1, Math.min(limit, 20));
    long cid = scope.activeCompanyId(u);
    var page = client.search(u, MODEL, domain(null), ctx(u, null, cid),
        List.of("id", "statusSelect", "inTaxTotal", "createdOn"), n, List.of("-createdOn"));
    List<ExpenseSummary> out = new ArrayList<>();
    for (Map<String, Object> row : page.data()) {
      Status st = row.get("statusSelect") instanceof Number c ? Status.ofCode(c.intValue()) : null;
      out.add(new ExpenseSummary(
          ((Number) row.get("id")).longValue(),
          st == null ? "UNKNOWN" : st.name(),
          decimal(row.get("inTaxTotal")).setScale(2, RoundingMode.HALF_UP),
          row.get("createdOn") == null ? null : row.get("createdOn").toString()));
    }
    return new ExpenseList(page.total(), out);
  }

  /**
   * Notes avec leurs lignes. Sans expenseId : les plus récentes ; avec : cette note seulement
   * (le filtre sur l'employé garantit qu'on ne lit que les notes de l'utilisateur).
   */
  public ExpenseDetailsList details(UserCtx u, Long expenseId, int limit) {
    int n = Math.max(1, Math.min(limit, 10));
    long cid = scope.activeCompanyId(u);
    String domain = domain(null);
    Map<String, Object> ctx = ctx(u, null, cid);
    if (expenseId != null) {
      domain += " AND self.id = :eid";
      ctx.put("eid", expenseId);
      n = 1;
    }
    var page = client.search(u, MODEL, domain, ctx,
        List.of("id", "statusSelect", "inTaxTotal", "createdOn"), n, List.of("-createdOn"));

    List<ExpenseDetails> out = new ArrayList<>();
    for (Map<String, Object> row : page.data()) {
      long id = ((Number) row.get("id")).longValue();
      Status st = row.get("statusSelect") instanceof Number c ? Status.ofCode(c.intValue()) : null;
      out.add(new ExpenseDetails(id, st == null ? "UNKNOWN" : st.name(),
          decimal(row.get("inTaxTotal")).setScale(2, RoundingMode.HALF_UP),
          row.get("createdOn") == null ? null : row.get("createdOn").toString(),
          lines(u, id, cid)));
    }
    return new ExpenseDetailsList(page.total(), out);
  }

  /** Lignes d'une note, via la liste de la note (même champ que celui utilisé à la création). */
  private List<LineSummary> lines(UserCtx u, long expenseId, long companyId) {
    String domain = "self.id in (select l.id from " + MODEL + " e join e." + linesField
        + " l where e.employee.user.id = :uid and e.company.id = :cid and e.id = :eid)";
    var page = client.search(u, LINE_MODEL, domain, Map.of("uid", u.userId(), "cid", companyId, "eid", expenseId),
        List.of("id", "expenseDate", "totalAmount", "totalTax", "comments", "expenseProduct.name"),
        50, List.of("expenseDate"));

    List<LineSummary> out = new ArrayList<>();
    for (Map<String, Object> row : page.data()) {
      Object cat = row.get("expenseProduct.name");
      if (cat == null && row.get("expenseProduct") instanceof Map<?, ?> p) cat = p.get("name");
      String comments = row.get("comments") == null ? null : row.get("comments").toString();
      if (comments != null && comments.length() > 200) comments = comments.substring(0, 200);
      out.add(new LineSummary(
          ((Number) row.get("id")).longValue(),
          row.get("expenseDate") == null ? null : row.get("expenseDate").toString(),
          cat == null ? null : cat.toString(),
          decimal(row.get("totalAmount")).setScale(2, RoundingMode.HALF_UP),
          decimal(row.get("totalTax")).setScale(2, RoundingMode.HALF_UP),
          comments));
    }
    return out;
  }

  private static String domain(Status status) {
    String d = "self.employee.user.id = :uid AND self.company.id = :cid"; // société active uniquement
    return status == null ? d : d + " AND self.statusSelect = :st";
  }

  private static Map<String, Object> ctx(UserCtx u, Status status, long companyId) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("uid", u.userId());
    m.put("cid", companyId);
    if (status != null) m.put("st", status.code);
    return m;
  }

  private static BigDecimal decimal(Object v) {
    return v == null ? BigDecimal.ZERO : new BigDecimal(v.toString());
  }
}
