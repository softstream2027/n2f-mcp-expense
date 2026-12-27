package com.softstream.mcp.expense;

import com.softstream.mcp.axelor.AxelorClient;
import com.softstream.mcp.axelor.UserCtx;
import com.softstream.mcp.axelor.UserScopeService;
import java.math.BigDecimal;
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
  static final String LINE_MODEL = "com.axelor.apps.hr.db.ExpenseLine";
  static final int MAX_ROWS = 500;
  /** Garde-fou : au-delà, le résultat est signalé comme partiel. */
  static final int MAX_SCAN = 5000;

  /** Valeurs de Expense.statusSelect (constantes de Expense.xml). */
  public enum Status {
    DRAFT(1), WAITING_VALIDATION(2), VALIDATED(3), REIMBURSED(4), REFUSED(5), CANCELED(6);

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
        case "EN_ATTENTE", "ATTENTE", "A_VALIDER", "DEMANDEE", "CONFIRMEE": return WAITING_VALIDATION;
        case "VALIDEE", "VALIDE": return VALIDATED;
        case "REMBOURSEE", "REMBOURSE": return REIMBURSED;
        case "REFUSEE", "REFUSE": return REFUSED;
        case "ANNULEE", "ANNULE": return CANCELED;
        default:
      }
      for (Status s : values()) if (s.name().equals(k)) return s;
      throw new IllegalArgumentException("Statut inconnu : '" + raw + "'. Valeurs possibles : "
          + java.util.Arrays.toString(values()));
    }
  }

  /*
   * Devises : les montants « company* » sont dans la devise de la société (seuls additionnables) ;
   * les autres sont dans la devise d'origine de la ligne ou de la note. Aucune conversion n'est recalculée ici.
   */
  /** totalInclTax est en devise société ; unconverted compte les notes exclues faute de montant converti. */
  public record AmountTotal(long count, BigDecimal totalInclTax, boolean truncated, String currency,
                            int unconverted) {}
  public record ExpenseSummary(long id, String status, BigDecimal amountInclTax, String createdOn,
                               String currency, BigDecimal companyAmountInclTax, String companyCurrency,
                               Long employeeId, String employeeName) {}
  public record ExpenseList(long total, List<ExpenseSummary> expenses) {}

  public record LineSummary(long id, String date, String category, BigDecimal amountInclTax,
                            BigDecimal tax, String comments, String currency,
                            BigDecimal companyAmountInclTax, String companyCurrency) {}
  public record ExpenseDetails(long id, String status, BigDecimal amountInclTax, String createdOn,
                               List<LineSummary> lines,
                               List<KilometricLine> kilometricLines) {}
  public record ExpenseDetailsList(long total, List<ExpenseDetails> expenses) {}

  /** Montants d'une ligne ; null si non renseignés ou non convertis. */
  public record Amounts(BigDecimal exclTax, BigDecimal tax, BigDecimal inclTax, String currency,
                        BigDecimal companyExclTax, BigDecimal companyTax, BigDecimal companyInclTax,
                        String companyCurrency) {}
  public record GeneralLine(long id, long expenseId, String status, String date, String category,
                            Amounts amounts, String comments, Long employeeId, String employeeName) {}
  public record KilometricLine(long id, long expenseId, String status, String date, String fromCity,
                               String toCity, String tripType, BigDecimal distanceKm,
                               String allowanceParam, Amounts amounts, String comments,
                               Long employeeId, String employeeName) {}
  public record Rows<T>(List<T> items, boolean truncated) {}

  private static final List<String> NOTE_FIELDS = List.of("id", "statusSelect", "inTaxTotal", "createdOn",
      "currency.code", "companyInTaxTotal", "company.currency.code", "employee.id", "employee.name");

  /** Périmètre d'une lecture : toujours une société, plus les conditions sur la note. */
  private record Access(long companyId, boolean team, Long employeeId) {}

  private final AxelorClient client;
  private final UserScopeService scope;
  private final String linesField;
  private final String managerRole;
  private final String managerGroup;

  public ExpenseService(
      AxelorClient client,
      UserScopeService scope,
      @Value("${expense.lines-field:generalExpenseLineList}") String linesField,
      @Value("${expense.manager-role:n2f manager}") String managerRole,
      @Value("${expense.manager-group:N2F}") String managerGroup) {
    if (!linesField.matches("[A-Za-z][A-Za-z0-9]*")) {
      throw new IllegalArgumentException("expense.lines-field invalide : " + linesField);
    }
    this.client = client;
    this.scope = scope;
    this.linesField = linesField;
    this.managerRole = managerRole.trim();
    this.managerGroup = managerGroup.trim();
  }

  public long count(UserCtx u, Status status) {
    long cid = scope.activeCompanyId(u);
    return client.search(u, MODEL, domain(status), ctx(u, status, cid), List.of("id"), 1, null).total();
  }

  /** Somme TTC de toutes les notes en devise société ; `truncated` au-delà de MAX_SCAN. */
  public AmountTotal total(UserCtx u, Status status) {
    Rows<ExpenseSummary> rows = notes(u, status);
    BigDecimal sum = BigDecimal.ZERO;
    String currency = null;
    int unconverted = 0;
    for (ExpenseSummary e : rows.items()) {
      if (e.companyCurrency() != null) currency = e.companyCurrency();
      if (e.companyAmountInclTax() == null) unconverted++;
      else sum = sum.add(e.companyAmountInclTax());
    }
    long n = rows.truncated() ? count(u, status) : rows.items().size();
    return new AmountTotal(n, sum, rows.truncated(), currency, unconverted);
  }

  public ExpenseList recent(UserCtx u, int limit) {
    int n = Math.max(1, Math.min(limit, 20));
    long cid = scope.activeCompanyId(u);
    var page = client.search(u, MODEL, domain(null), ctx(u, null, cid),
        NOTE_FIELDS, n, List.of("-createdOn"));
    List<ExpenseSummary> out = new ArrayList<>();
    for (Map<String, Object> row : page.data()) out.add(summary(row));
    return new ExpenseList(page.total(), out);
  }

  /** Toutes les notes de l'utilisateur (société active). */
  public Rows<ExpenseSummary> notes(UserCtx u, Status status) {
    return noteRows(u, own(u), status);
  }

  /** Notes des employés de la société active, réservé au responsable. */
  public Rows<ExpenseSummary> teamNotes(UserCtx u, Status status, Long employeeId) {
    return noteRows(u, team(u, status, employeeId), status);
  }

  private Rows<ExpenseSummary> noteRows(UserCtx u, Access access, Status status) {
    Map<String, Object> ctx = new LinkedHashMap<>();
    String domain = where(u, "self", access, status, ctx);
    var rows = fetchAll(u, MODEL, domain, ctx, NOTE_FIELDS);
    return new Rows<>(rows.items().stream().map(ExpenseService::summary).toList(), rows.truncated());
  }

  private Access own(UserCtx u) {
    return new Access(scope.activeCompanyId(u), false, null);
  }

  /**
   * Seul point d'accès aux données d'autrui : isBpmAdministrator, groupe et rôle (direct ou via le
   * groupe) sont tous requis, sur une société rattachée à l'utilisateur. Refus par défaut.
   */
  private Access team(UserCtx u, Status status, Long employeeId) {
    long cid = scope.activeCompanyId(u);
    if (managerRole.isEmpty() || managerGroup.isEmpty() || !(isManager(u, cid, "u.roles") || isManager(u, cid, "u.group.roles"))) {
      throw new SecurityException("Accès refusé : réservé au responsable de la société active");
    }
    if (status == Status.DRAFT) {
      throw new IllegalArgumentException("Les brouillons des employés ne sont pas consultables");
    }
    return new Access(cid, true, employeeId);
  }

  private boolean isManager(UserCtx u, long companyId, String rolesPath) {
    String join = rolesPath.equals("u.roles") ? "join u.roles r" : "join u.group g join g.roles r";
    String domain = "self.id = :uid AND self.isBpmAdministrator = true AND self.group.code = :grp "
        + "AND self.id in (select u.id from com.axelor.auth.db.User u "
        + "join u.companySet c " + join + " where u.id = :uid and c.id = :cid and r.name = :role)";
    return !client.search(u, "com.axelor.auth.db.User", domain,
        Map.of("uid", u.userId(), "cid", companyId, "role", managerRole, "grp", managerGroup), List.of("id"), 1, null)
        .data().isEmpty();
  }

  /** Construit le filtre d'une note ; `p` est le chemin vers la note. */
  private static String where(UserCtx u, String p, Access access, Status status, Map<String, Object> ctx) {
    String d = p + ".company.id = :cid";
    ctx.put("cid", access.companyId());
    if (!access.team()) {
      d += " AND " + p + ".employee.user.id = :uid";
      ctx.put("uid", u.userId());
    } else {
      d += " AND " + p + ".statusSelect != " + Status.DRAFT.code;
      if (access.employeeId() != null) {
        d += " AND " + p + ".employee.id = :emp";
        ctx.put("emp", access.employeeId());
      }
    }
    if (status != null) {
      d += " AND " + p + ".statusSelect = :st";
      ctx.put("st", status.code);
    }
    return d;
  }

  public Rows<GeneralLine> generalLines(UserCtx u, Status status, Long expenseId) {
    return generalRows(u, own(u), status, expenseId);
  }

  public Rows<GeneralLine> teamGeneralLines(UserCtx u, Status status, Long employeeId) {
    return generalRows(u, team(u, status, employeeId), status, null);
  }

  private Rows<GeneralLine> generalRows(UserCtx u, Access access, Status status, Long expenseId) {
    var rows = lineRows(u, "generalExpense", access, status, expenseId,
        List.of("expenseProduct.name"));
    return new Rows<>(rows.items().stream().map(r -> new GeneralLine(
        id(r), parentId(r, "generalExpense"), parentStatus(r, "generalExpense"),
        text(value(r, "expenseDate")), text(value(r, "expenseProduct.name")),
        amounts(r, "generalExpense"), comments(r),
        employeeId(r, "generalExpense."), text(value(r, "generalExpense.employee.name")))).toList(), rows.truncated());
  }

  public Rows<KilometricLine> kilometricLines(UserCtx u, Status status, Long expenseId) {
    return kilometricRows(u, own(u), status, expenseId);
  }

  public Rows<KilometricLine> teamKilometricLines(UserCtx u, Status status, Long employeeId) {
    return kilometricRows(u, team(u, status, employeeId), status, null);
  }

  private Rows<KilometricLine> kilometricRows(UserCtx u, Access access, Status status, Long expenseId) {
    var rows = lineRows(u, "kilometricExpense", access, status, expenseId,
        List.of("fromCity", "toCity", "distance", "kilometricTypeSelect", "kilometricAllowParam.name"));
    return new Rows<>(rows.items().stream().map(r -> new KilometricLine(
        id(r), parentId(r, "kilometricExpense"), parentStatus(r, "kilometricExpense"),
        text(value(r, "expenseDate")), text(r.get("fromCity")), text(r.get("toCity")),
        tripType(r.get("kilometricTypeSelect")), number(r.get("distance")),
        text(value(r, "kilometricAllowParam.name")),
        amounts(r, "kilometricExpense"), comments(r),
        employeeId(r, "kilometricExpense."), text(value(r, "kilometricExpense.employee.name")))).toList(), rows.truncated());
  }

  /** Lignes rattachées à une note de l'utilisateur par la relation donnée. */
  private Rows<Map<String, Object>> lineRows(UserCtx u, String parent, Access access, Status status,
      Long expenseId, List<String> extraFields) {
    String p = "self." + parent;
    Map<String, Object> ctx = new LinkedHashMap<>();
    String domain = where(u, p, access, status, ctx);
    if (expenseId != null) {
      domain += " AND " + p + ".id = :eid";
      ctx.put("eid", expenseId);
    }
    List<String> fields = new ArrayList<>(List.of("id", "expenseDate", "untaxedAmount", "totalTax",
        "totalAmount", "comments", parent + ".id", parent + ".statusSelect", "companyUntaxedAmount", "companyTotalTax",
        "companyTotalAmount", "currency.code", parent + ".currency.code", parent + ".company.currency.code"));
    fields.addAll(List.of(parent + ".employee.id", parent + ".employee.name"));
    fields.addAll(extraFields);
    return fetchAll(u, LINE_MODEL, domain, ctx, fields);
  }

  /** Pagination par identifiant croissant, sans dépendre d'un offset. */
  private Rows<Map<String, Object>> fetchAll(UserCtx u, String model, String domain,
      Map<String, Object> ctx, List<String> fields) {
    List<Map<String, Object>> all = new ArrayList<>();
    long after = 0;
    while (true) {
      Map<String, Object> pageCtx = new LinkedHashMap<>(ctx);
      pageCtx.put("after", after);
      var page = client.search(u, model, "(" + domain + ") AND self.id > :after", pageCtx, fields,
          MAX_ROWS, List.of("id"));
      all.addAll(page.data());
      boolean more = !page.data().isEmpty() && page.total() > page.data().size();
      if (!more) return new Rows<>(all, false);
      if (all.size() >= MAX_SCAN) return new Rows<>(all, true);
      after = id(page.data().get(page.data().size() - 1));
    }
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
        NOTE_FIELDS, n, List.of("-createdOn"));

    List<ExpenseDetails> out = new ArrayList<>();
    for (Map<String, Object> row : page.data()) {
      ExpenseSummary e = summary(row);
      out.add(new ExpenseDetails(e.id(), e.status(), e.amountInclTax(), e.createdOn(),
          lines(u, e, cid),
          kilometricRows(u, new Access(cid, false, null), null, e.id()).items()));
    }
    return new ExpenseDetailsList(page.total(), out);
  }

  /** Lignes d'une note, via la liste de la note (même champ que celui utilisé à la création). */
  private List<LineSummary> lines(UserCtx u, ExpenseSummary expense, long companyId) {
    String domain = "self.id in (select l.id from " + MODEL + " e join e." + linesField
        + " l where e.employee.user.id = :uid and e.company.id = :cid and e.id = :eid)";
    var page = client.search(u, LINE_MODEL, domain,
        Map.of("uid", u.userId(), "cid", companyId, "eid", expense.id()),
        List.of("id", "expenseDate", "totalAmount", "totalTax", "comments", "expenseProduct.name",
            "currency.code", "companyTotalAmount"),
        50, List.of("expenseDate"));

    List<LineSummary> out = new ArrayList<>();
    for (Map<String, Object> row : page.data()) {
      String currency = first(text(value(row, "currency.code")), expense.currency());
      boolean same = currency != null && currency.equals(expense.companyCurrency());
      out.add(new LineSummary(id(row), text(value(row, "expenseDate")),
          text(value(row, "expenseProduct.name")), decimal(row.get("totalAmount")),
          decimal(row.get("totalTax")), comments(row), currency,
          converted(row.get("companyTotalAmount"), row.get("totalAmount"), same),
          expense.companyCurrency()));
    }
    return out;
  }

  private static Amounts amounts(Map<String, Object> r, String parent) {
    String currency = first(text(value(r, "currency.code")), text(value(r, parent + ".currency.code")));
    String company = text(value(r, parent + ".company.currency.code"));
    boolean same = currency != null && currency.equals(company);
    return new Amounts(number(r.get("untaxedAmount")), number(r.get("totalTax")),
        number(r.get("totalAmount")), currency,
        converted(r.get("companyUntaxedAmount"), r.get("untaxedAmount"), same),
        converted(r.get("companyTotalTax"), r.get("totalTax"), same),
        converted(r.get("companyTotalAmount"), r.get("totalAmount"), same), company);
  }

  /**
   * Montant en devise société. Un « company » vide, ou à zéro alors que l'origine ne l'est pas, est
   * considéré absent ; l'origine n'est alors reprise que si les deux devises sont identiques.
   */
  private static BigDecimal converted(Object companyValue, Object originalValue, boolean sameCurrency) {
    BigDecimal company = number(companyValue);
    BigDecimal original = number(originalValue);
    boolean missing = company == null
        || (company.signum() == 0 && original != null && original.signum() != 0);
    if (!missing) return company;
    return sameCurrency ? original : null;
  }

  private static String first(String a, String b) {
    return a != null ? a : b;
  }

  private static ExpenseSummary summary(Map<String, Object> row) {
    String currency = text(value(row, "currency.code"));
    String company = text(value(row, "company.currency.code"));
    boolean same = currency != null && currency.equals(company);
    return new ExpenseSummary(id(row), statusName(row.get("statusSelect")),
        decimal(row.get("inTaxTotal")), text(row.get("createdOn")), currency,
        converted(row.get("companyInTaxTotal"), row.get("inTaxTotal"), same), company,
        employeeId(row, ""), text(value(row, "employee.name")));
  }

  private static Long employeeId(Map<String, Object> row, String prefix) {
    return value(row, prefix + "employee.id") instanceof Number n ? n.longValue() : null;
  }

  /** Accepte les deux formes de réponse : clé "a.b" ou objets imbriqués. */
  private static Object value(Map<?, ?> row, String path) {
    if (row.containsKey(path)) return row.get(path);
    int dot = path.indexOf('.');
    if (dot < 0 || !(row.get(path.substring(0, dot)) instanceof Map<?, ?> child)) return null;
    return value(child, path.substring(dot + 1));
  }

  private static long id(Map<String, Object> row) {
    return ((Number) row.get("id")).longValue();
  }

  private static long parentId(Map<String, Object> row, String parent) {
    return value(row, parent + ".id") instanceof Number n ? n.longValue() : 0;
  }

  private static String parentStatus(Map<String, Object> row, String parent) {
    return statusName(value(row, parent + ".statusSelect"));
  }

  private static String statusName(Object code) {
    Status st = code instanceof Number n ? Status.ofCode(n.intValue()) : null;
    return st == null ? "UNKNOWN" : st.name();
  }

  private static String tripType(Object code) {
    if (!(code instanceof Number n)) return null;
    return n.intValue() == 1 ? "ONE_WAY" : n.intValue() == 2 ? "ROUND_TRIP" : null;
  }

  private static String text(Object v) {
    return v == null ? null : v.toString();
  }

  private static String comments(Map<String, Object> row) {
    String c = text(row.get("comments"));
    return c != null && c.length() > 200 ? c.substring(0, 200) : c;
  }

  private static BigDecimal number(Object v) {
    return v == null ? null : new BigDecimal(v.toString());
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