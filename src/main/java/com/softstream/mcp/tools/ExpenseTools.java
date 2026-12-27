package com.softstream.mcp.tools;

import com.softstream.mcp.axelor.UserCtx;
import com.softstream.mcp.expense.ExpenseService;
import com.softstream.mcp.expense.ExpenseService.AmountTotal;
import com.softstream.mcp.expense.ExpenseService.Amounts;
import com.softstream.mcp.expense.ExpenseService.ExpenseDetailsList;
import com.softstream.mcp.expense.ExpenseService.ExpenseList;
import com.softstream.mcp.expense.ExpenseService.ExpenseSummary;
import com.softstream.mcp.expense.ExpenseService.GeneralLine;
import com.softstream.mcp.expense.ExpenseService.KilometricLine;
import com.softstream.mcp.expense.ExpenseService.Rows;
import com.softstream.mcp.expense.ExpenseService.Status;
import java.math.BigDecimal;
import java.text.Normalizer;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.function.Predicate;
import org.springaicommunity.mcp.annotation.McpMeta;
import org.springaicommunity.mcp.annotation.McpTool;
import org.springaicommunity.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

/**
 * Tools en lecture seule. L'identité vient de _meta (renseigné par l'agent), jamais d'un argument du LLM.
 */
@Component
public class ExpenseTools {

  public record ExpenseCount(long count, String status) {}
  public record StatusStats(String status, long count, BigDecimal totalInclTax, boolean truncated,
                            String currency, int unconverted) {}
  public record Found<T>(boolean complete, int matching, List<T> items) {}

  /**
   * Totaux en devise société. amountExclTax et tax sont null si une ligne ne les renseigne pas ;
   * unconvertedLines sont exclues de amountInclTax. originalAmounts : TTC par devise d'origine.
   */
  public record Total(int lineCount, BigDecimal amountInclTax, BigDecimal amountExclTax, BigDecimal tax,
                      int unconvertedLines, Map<String, BigDecimal> originalAmounts) {}
  public record GeneralSummary(Total total, Map<String, Total> byCategory, Map<String, Total> byMonth,
                               Map<String, Total> byYear, Map<String, Total> byStatus) {}
  public record KmTotal(Total amounts, BigDecimal distanceKm, int linesWithoutDistance) {}
  public record KmSummary(KmTotal total, Map<String, KmTotal> byAllowanceParam,
                          Map<String, KmTotal> byMonth, Map<String, KmTotal> byYear,
                          Map<String, KmTotal> byStatus) {}
  public record Comparison(Total general, Total kilometric, BigDecimal distanceKm) {}
  public record TeamSummary(Total general, KmTotal kilometric, Map<String, Total> generalByEmployee,
                            Map<String, KmTotal> kilometricByEmployee) {}
  private static final String TEAM =
      " Réservé au responsable : employés de la société active uniquement, brouillons exclus.";
  private static final String EMPLOYEE = "Identifiant Axelor de l'employé (filtre optionnel)";

  public record Report<T>(boolean complete, String companyCurrency, T data) {}

  private static final String STATUSES =
      "DRAFT (brouillon), WAITING_VALIDATION (en attente de validation), VALIDATED (validée, non remboursée), "
          + "REIMBURSED (remboursée), REFUSED (refusée), CANCELED (annulée)";
  private static final String STATUS_PARAM = "Statut optionnel : " + STATUSES;
  private static final String FROM = "Date de dépense minimale AAAA-MM-JJ, incluse";
  private static final String TO = "Date de dépense maximale AAAA-MM-JJ, incluse";
  private static final String SUMMARY_NOTE =
      " Sans filtre de statut, les brouillons, refusés et annulés sont INCLUS : voir byStatus. "
          + "complete=false signale un résultat partiel.";

  private final ExpenseService service;

  public ExpenseTools(ExpenseService service) {
    this.service = service;
  }

  @McpTool(name = "countMyExpenses",
      description = "Retourne le nombre total de notes de frais de l'utilisateur connecté (société active uniquement), tous statuts confondus")
  public ExpenseCount countMyExpenses(McpMeta meta) {
    return new ExpenseCount(service.count(UserCtx.from(meta), null), "ALL");
  }

  @McpTool(name = "countMyExpensesByStatus",
      description = "Retourne le nombre de notes de frais de l'utilisateur connecté (société active uniquement) pour un statut donné")
  public ExpenseCount countMyExpensesByStatus(
      McpMeta meta,
      @McpToolParam(description = "Statut : " + STATUSES, required = true) String status) {
    Status st = Status.parse(status);
    if (st == null) throw new IllegalArgumentException("Statut requis : " + STATUSES);
    return new ExpenseCount(service.count(UserCtx.from(meta), st), st.name());
  }

  @McpTool(name = "totalMyExpenses",
      description = "Retourne le montant total TTC, en devise de la société, des notes de frais de l'utilisateur connecté (société active uniquement), "
          + "éventuellement limité à un statut. Le champ truncated indique un total partiel.")
  public AmountTotal totalMyExpenses(
      McpMeta meta,
      @McpToolParam(description = "Statut optionnel : " + STATUSES, required = false) String status) {
    return service.total(UserCtx.from(meta), Status.parse(status));
  }

  @McpTool(name = "listMyRecentExpenses",
      description = "Liste les notes de frais les plus récentes de l'utilisateur connecté (société active uniquement) "
          + "(identifiant, statut, montant TTC, date de création), sans le détail des lignes. "
          + "Le champ total donne le nombre total de notes de l'utilisateur.")
  public ExpenseList listMyRecentExpenses(
      McpMeta meta,
      @McpToolParam(description = "Nombre de notes à retourner, entre 1 et 20 (10 par défaut)", required = false)
      Integer limit) {
    return service.recent(UserCtx.from(meta), limit == null ? 10 : limit);
  }

  @McpTool(name = "getMyExpenseDetails",
      description = "Retourne le détail des notes de frais de l'utilisateur connecté (société active uniquement) avec TOUTES leurs lignes : "
          + "lines (frais généraux) et kilometricLines (frais kilométriques). Sans expenseId : les notes les plus récentes ; "
          + "avec expenseId : cette note uniquement.")
  public ExpenseDetailsList getMyExpenseDetails(
      McpMeta meta,
      @McpToolParam(description = "Identifiant de la note (optionnel)", required = false) Long expenseId,
      @McpToolParam(description = "Nombre de notes si expenseId est absent, entre 1 et 10 (5 par défaut)",
          required = false) Integer limit) {
    return service.details(UserCtx.from(meta), expenseId, limit == null ? 5 : limit);
  }

  @McpTool(name = "getMyExpenseStatsByStatus",
      description = "Nombre et montant TTC de toutes les notes de frais, pour chaque statut. truncated=true indique un montant partiel.")
  public List<StatusStats> getMyExpenseStatsByStatus(McpMeta meta) {
    UserCtx user = UserCtx.from(meta);
    List<StatusStats> out = new ArrayList<>();
    for (Status st : Status.values()) {
      AmountTotal t = service.total(user, st);
      out.add(new StatusStats(st.name(), t.count(), t.totalInclTax(), t.truncated(), t.currency(), t.unconverted()));
    }
    return out;
  }

  @McpTool(name = "searchMyExpenses",
      description = "Recherche des notes de frais (tous types) par statut, date de CRÉATION de la note et montant TTC, "
          + "les plus récentes d'abord.")
  public Found<ExpenseSummary> searchMyExpenses(
      McpMeta meta,
      @McpToolParam(description = STATUS_PARAM, required = false) String status,
      @McpToolParam(description = "Créée à partir du AAAA-MM-JJ", required = false) String createdFrom,
      @McpToolParam(description = "Créée jusqu'au AAAA-MM-JJ", required = false) String createdTo,
      @McpToolParam(description = "Montant TTC minimal en devise société", required = false) BigDecimal minAmount,
      @McpToolParam(description = "Montant TTC maximal en devise société", required = false) BigDecimal maxAmount,
      @McpToolParam(description = "Résultats retournés, 1 à 50 (20 par défaut)", required = false) Integer limit) {
    Predicate<String> period = period(createdFrom, createdTo);
    Rows<ExpenseSummary> rows = service.notes(UserCtx.from(meta), Status.parse(status));
    List<ExpenseSummary> found = rows.items().stream()
        .filter(e -> period.test(e.createdOn()) && inRange(e.companyAmountInclTax(), minAmount, maxAmount))
        .sorted((a, b) -> Objects.toString(b.createdOn(), "").compareTo(Objects.toString(a.createdOn(), "")))
        .toList();
    return page(rows.truncated(), found, limit);
  }

  @McpTool(name = "searchMyGeneralExpenses",
      description = "Liste détaillée des lignes de frais généraux (restaurant, hôtel, transport, parking...), "
          + "les plus récentes d'abord. Ne contient pas les frais kilométriques.")
  public Found<GeneralLine> searchMyGeneralExpenses(
      McpMeta meta,
      @McpToolParam(description = STATUS_PARAM, required = false) String status,
      @McpToolParam(description = FROM, required = false) String dateFrom,
      @McpToolParam(description = TO, required = false) String dateTo,
      @McpToolParam(description = "Texte contenu dans le nom de la catégorie", required = false) String category,
      @McpToolParam(description = "Montant TTC minimal en devise société d'une ligne", required = false) BigDecimal minAmount,
      @McpToolParam(description = "Montant TTC maximal en devise société d'une ligne", required = false) BigDecimal maxAmount,
      @McpToolParam(description = "Identifiant de la note", required = false) Long expenseId,
      @McpToolParam(description = "Résultats retournés, 1 à 50 (20 par défaut)", required = false) Integer limit) {
    Rows<GeneralLine> rows = general(meta, status, dateFrom, dateTo, category, expenseId);
    List<GeneralLine> found = rows.items().stream()
        .filter(l -> inRange(l.amounts().companyInclTax(), minAmount, maxAmount))
        .sorted((a, b) -> Objects.toString(b.date(), "").compareTo(Objects.toString(a.date(), "")))
        .toList();
    return page(rows.truncated(), found, limit);
  }

  @McpTool(name = "searchMyKilometricExpenses",
      description = "Liste des frais kilométriques : date, départ, arrivée, aller simple ou retour, distance, "
          + "barème (allowanceParam) et indemnité enregistrée, les plus récents d'abord.")
  public Found<KilometricLine> searchMyKilometricExpenses(
      McpMeta meta,
      @McpToolParam(description = STATUS_PARAM, required = false) String status,
      @McpToolParam(description = FROM, required = false) String dateFrom,
      @McpToolParam(description = TO, required = false) String dateTo,
      @McpToolParam(description = "Ville de départ ou d'arrivée", required = false) String city,
      @McpToolParam(description = "Montant TTC minimal en devise société", required = false) BigDecimal minAmount,
      @McpToolParam(description = "Montant TTC maximal en devise société", required = false) BigDecimal maxAmount,
      @McpToolParam(description = "Identifiant de la note", required = false) Long expenseId,
      @McpToolParam(description = "Résultats retournés, 1 à 50 (20 par défaut)", required = false) Integer limit) {
    Rows<KilometricLine> rows = kilometric(meta, status, dateFrom, dateTo, expenseId);
    String wanted = normalize(city);
    List<KilometricLine> found = rows.items().stream()
        .filter(l -> inRange(l.amounts().companyInclTax(), minAmount, maxAmount))
        .filter(l -> normalize(l.fromCity()).contains(wanted) || normalize(l.toCity()).contains(wanted))
        .sorted((a, b) -> Objects.toString(b.date(), "").compareTo(Objects.toString(a.date(), "")))
        .toList();
    return page(rows.truncated(), found, limit);
  }

  @McpTool(name = "summarizeMyGeneralExpenses",
      description = "Totaux des frais généraux en devise société : global, par catégorie, mois, année et statut." + SUMMARY_NOTE)
  public Report<GeneralSummary> summarizeMyGeneralExpenses(
      McpMeta meta,
      @McpToolParam(description = STATUS_PARAM, required = false) String status,
      @McpToolParam(description = FROM, required = false) String dateFrom,
      @McpToolParam(description = TO, required = false) String dateTo,
      @McpToolParam(description = "Texte contenu dans le nom de la catégorie", required = false) String category) {
    Rows<GeneralLine> rows = general(meta, status, dateFrom, dateTo, category, null);
    List<GeneralLine> lines = rows.items();
    Total total = generalTotal(lines);
    GeneralSummary data = new GeneralSummary(total,
        totals(lines, l -> label(l.category()), ExpenseTools::generalTotal),
        totals(lines, l -> cut(l.date(), 7), ExpenseTools::generalTotal),
        totals(lines, l -> cut(l.date(), 4), ExpenseTools::generalTotal),
        totals(lines, GeneralLine::status, ExpenseTools::generalTotal));
    return new Report<>(!rows.truncated() && total.unconvertedLines() == 0,
        companyCurrency(lines, GeneralLine::amounts), data);
  }

  @McpTool(name = "summarizeMyKilometricExpenses",
      description = "Kilomètres et indemnités en devise société : global, par barème, mois, année et statut." + SUMMARY_NOTE)
  public Report<KmSummary> summarizeMyKilometricExpenses(
      McpMeta meta,
      @McpToolParam(description = STATUS_PARAM, required = false) String status,
      @McpToolParam(description = FROM, required = false) String dateFrom,
      @McpToolParam(description = TO, required = false) String dateTo) {
    Rows<KilometricLine> rows = kilometric(meta, status, dateFrom, dateTo, null);
    List<KilometricLine> lines = rows.items();
    KmTotal total = kmTotal(lines);
    KmSummary data = new KmSummary(total,
        totals(lines, l -> label(l.allowanceParam()), ExpenseTools::kmTotal),
        totals(lines, l -> cut(l.date(), 7), ExpenseTools::kmTotal),
        totals(lines, l -> cut(l.date(), 4), ExpenseTools::kmTotal),
        totals(lines, KilometricLine::status, ExpenseTools::kmTotal));
    return new Report<>(!rows.truncated() && total.amounts().unconvertedLines() == 0,
        companyCurrency(lines, KilometricLine::amounts), data);
  }

  @McpTool(name = "compareMyExpenseTypes",
      description = "Compare frais généraux et kilométriques en devise société, sur une période de dépense." + SUMMARY_NOTE)
  public Report<Comparison> compareMyExpenseTypes(
      McpMeta meta,
      @McpToolParam(description = STATUS_PARAM, required = false) String status,
      @McpToolParam(description = FROM, required = false) String dateFrom,
      @McpToolParam(description = TO, required = false) String dateTo) {
    Rows<GeneralLine> general = general(meta, status, dateFrom, dateTo, null, null);
    Rows<KilometricLine> km = kilometric(meta, status, dateFrom, dateTo, null);
    Total g = generalTotal(general.items());
    KmTotal k = kmTotal(km.items());
    boolean complete = !general.truncated() && !km.truncated()
        && g.unconvertedLines() == 0 && k.amounts().unconvertedLines() == 0;
    String currency = companyCurrency(general.items(), GeneralLine::amounts);
    if (currency == null) currency = companyCurrency(km.items(), KilometricLine::amounts);
    return new Report<>(complete, currency, new Comparison(g, k.amounts(), k.distanceKm()));
  }

  @McpTool(name = "searchTeamExpenses", description = "Notes de frais des employés." + TEAM)
  public Found<ExpenseSummary> searchTeamExpenses(
      McpMeta meta,
      @McpToolParam(description = STATUS_PARAM, required = false) String status,
      @McpToolParam(description = EMPLOYEE, required = false) Long employeeId,
      @McpToolParam(description = "Créée à partir du AAAA-MM-JJ", required = false) String createdFrom,
      @McpToolParam(description = "Créée jusqu'au AAAA-MM-JJ", required = false) String createdTo,
      @McpToolParam(description = "Résultats retournés, 1 à 50 (20 par défaut)", required = false) Integer limit) {
    Predicate<String> period = period(createdFrom, createdTo);
    Rows<ExpenseSummary> rows = service.teamNotes(UserCtx.from(meta), Status.parse(status), employeeId);
    List<ExpenseSummary> found = rows.items().stream()
        .filter(e -> period.test(e.createdOn()))
        .sorted((a, b) -> Objects.toString(b.createdOn(), "").compareTo(Objects.toString(a.createdOn(), "")))
        .toList();
    return page(rows.truncated(), found, limit);
  }

  @McpTool(name = "searchTeamGeneralExpenses", description = "Lignes de frais généraux des employés." + TEAM)
  public Found<GeneralLine> searchTeamGeneralExpenses(
      McpMeta meta,
      @McpToolParam(description = STATUS_PARAM, required = false) String status,
      @McpToolParam(description = EMPLOYEE, required = false) Long employeeId,
      @McpToolParam(description = FROM, required = false) String dateFrom,
      @McpToolParam(description = TO, required = false) String dateTo,
      @McpToolParam(description = "Résultats retournés, 1 à 50 (20 par défaut)", required = false) Integer limit) {
    Predicate<String> period = period(dateFrom, dateTo);
    Rows<GeneralLine> rows = service.teamGeneralLines(UserCtx.from(meta), Status.parse(status), employeeId);
    return page(rows.truncated(), rows.items().stream().filter(l -> period.test(l.date()))
        .sorted((a, b) -> Objects.toString(b.date(), "").compareTo(Objects.toString(a.date(), "")))
        .toList(), limit);
  }

  @McpTool(name = "searchTeamKilometricExpenses", description = "Frais kilométriques des employés." + TEAM)
  public Found<KilometricLine> searchTeamKilometricExpenses(
      McpMeta meta,
      @McpToolParam(description = STATUS_PARAM, required = false) String status,
      @McpToolParam(description = EMPLOYEE, required = false) Long employeeId,
      @McpToolParam(description = FROM, required = false) String dateFrom,
      @McpToolParam(description = TO, required = false) String dateTo,
      @McpToolParam(description = "Résultats retournés, 1 à 50 (20 par défaut)", required = false) Integer limit) {
    Predicate<String> period = period(dateFrom, dateTo);
    Rows<KilometricLine> rows = service.teamKilometricLines(UserCtx.from(meta), Status.parse(status), employeeId);
    return page(rows.truncated(), rows.items().stream().filter(l -> period.test(l.date()))
        .sorted((a, b) -> Objects.toString(b.date(), "").compareTo(Objects.toString(a.date(), "")))
        .toList(), limit);
  }

  @McpTool(name = "summarizeTeamExpenses",
      description = "Totaux en devise société, généraux et kilométriques, globaux et par employé. Sans filtre de statut, "
          + "les refusés et annulés sont inclus." + TEAM)
  public Report<TeamSummary> summarizeTeamExpenses(
      McpMeta meta,
      @McpToolParam(description = STATUS_PARAM, required = false) String status,
      @McpToolParam(description = EMPLOYEE, required = false) Long employeeId,
      @McpToolParam(description = FROM, required = false) String dateFrom,
      @McpToolParam(description = TO, required = false) String dateTo) {
    Predicate<String> period = period(dateFrom, dateTo);
    UserCtx user = UserCtx.from(meta);
    Status st = Status.parse(status);
    Rows<GeneralLine> general = service.teamGeneralLines(user, st, employeeId);
    Rows<KilometricLine> km = service.teamKilometricLines(user, st, employeeId);
    List<GeneralLine> g = general.items().stream().filter(l -> period.test(l.date())).toList();
    List<KilometricLine> k = km.items().stream().filter(l -> period.test(l.date())).toList();
    Total gt = generalTotal(g);
    KmTotal kt = kmTotal(k);
    boolean complete = !general.truncated() && !km.truncated()
        && gt.unconvertedLines() == 0 && kt.amounts().unconvertedLines() == 0;
    String currency = companyCurrency(g, GeneralLine::amounts);
    if (currency == null) currency = companyCurrency(k, KilometricLine::amounts);
    return new Report<>(complete, currency, new TeamSummary(gt, kt,
        totals(g, l -> label(l.employeeName()) + " #" + l.employeeId(), ExpenseTools::generalTotal),
        totals(k, l -> label(l.employeeName()) + " #" + l.employeeId(), ExpenseTools::kmTotal)));
  }

  private Rows<GeneralLine> general(McpMeta meta, String status, String from, String to, String category,
      Long expenseId) {
    Predicate<String> period = period(from, to);
    String wanted = normalize(category);
    Rows<GeneralLine> rows = service.generalLines(UserCtx.from(meta), Status.parse(status), expenseId);
    return new Rows<>(rows.items().stream()
        .filter(l -> period.test(l.date()) && normalize(l.category()).contains(wanted))
        .toList(), rows.truncated());
  }

  private Rows<KilometricLine> kilometric(McpMeta meta, String status, String from, String to, Long expenseId) {
    Predicate<String> period = period(from, to);
    Rows<KilometricLine> rows = service.kilometricLines(UserCtx.from(meta), Status.parse(status), expenseId);
    return new Rows<>(rows.items().stream().filter(l -> period.test(l.date())).toList(), rows.truncated());
  }

  private static <T> Found<T> page(boolean truncated, List<T> found, Integer limit) {
    int n = limit == null ? 20 : Math.max(1, Math.min(limit, 50));
    return new Found<>(!truncated, found.size(), found.stream().limit(n).toList());
  }

  private static <T> Map<String, List<T>> split(List<T> items, Function<T, String> key) {
    Map<String, List<T>> groups = new TreeMap<>();
    for (T item : items) groups.computeIfAbsent(key.apply(item), k -> new ArrayList<>()).add(item);
    return groups;
  }

  private static <T, R> Map<String, R> totals(List<T> items, Function<T, String> key, Function<List<T>, R> total) {
    Map<String, R> out = new TreeMap<>();
    split(items, key).forEach((k, v) -> out.put(k, total.apply(v)));
    return out;
  }

  private static Total generalTotal(List<GeneralLine> l) {
    return total(l, GeneralLine::amounts);
  }

  private static KmTotal kmTotal(List<KilometricLine> l) {
    int missing = (int) l.stream().filter(x -> x.distanceKm() == null).count();
    return new KmTotal(total(l, KilometricLine::amounts), sum(l, KilometricLine::distanceKm), missing);
  }

  private static <T> Total total(List<T> items, Function<T, Amounts> get) {
    List<Amounts> a = items.stream().map(get).toList();
    Map<String, BigDecimal> original = new TreeMap<>();
    for (Amounts x : a) {
      if (x.inclTax() != null) original.merge(label(x.currency()), x.inclTax(), BigDecimal::add);
    }
    int unconverted = (int) a.stream().filter(x -> x.companyInclTax() == null).count();
    return new Total(a.size(), sum(a, Amounts::companyInclTax), strictSum(a, Amounts::companyExclTax),
        strictSum(a, Amounts::companyTax), unconverted, original);
  }

  private static <T> String companyCurrency(List<T> items, Function<T, Amounts> get) {
    return items.stream().map(get).map(Amounts::companyCurrency).filter(Objects::nonNull).findFirst().orElse(null);
  }

  private static <T> BigDecimal sum(List<T> items, Function<T, BigDecimal> field) {
    return items.stream().map(field).filter(Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add);
  }

  private static <T> BigDecimal strictSum(List<T> items, Function<T, BigDecimal> field) {
    return items.stream().map(field).anyMatch(Objects::isNull) ? null : sum(items, field);
  }

  private static Predicate<String> period(String fromRaw, String toRaw) {
    LocalDate from = date(fromRaw);
    LocalDate to = date(toRaw);
    return value -> {
      if (from == null && to == null) return true;
      if (value == null) return false;
      LocalDate d = LocalDate.parse(value.substring(0, 10));
      return (from == null || !d.isBefore(from)) && (to == null || !d.isAfter(to));
    };
  }

  private static LocalDate date(String raw) {
    return raw == null || raw.isBlank() ? null : LocalDate.parse(raw.trim());
  }

  private static boolean inRange(BigDecimal value, BigDecimal min, BigDecimal max) {
    if (min == null && max == null) return true;
    return value != null && (min == null || value.compareTo(min) >= 0) && (max == null || value.compareTo(max) <= 0);
  }

  private static String label(String s) {
    return s == null ? "NON_RENSEIGNE" : s;
  }

  private static String cut(String date, int length) {
    return date == null ? "SANS_DATE" : date.substring(0, length);
  }

  private static String normalize(String s) {
    return s == null ? "" : Normalizer.normalize(s, Normalizer.Form.NFD)
        .replaceAll("\\p{M}", "").trim().toLowerCase(Locale.ROOT);
  }
}