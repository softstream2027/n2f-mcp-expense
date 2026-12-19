package com.softstream.mcp.tools;

import static com.softstream.mcp.tools.ToolSupport.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.softstream.mcp.axelor.AxelorClient;
import com.softstream.mcp.axelor.AxelorException;
import com.softstream.mcp.tools.Access.Caller;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springaicommunity.mcp.annotation.McpTool;
import org.springaicommunity.mcp.annotation.McpToolParam;
import org.springaicommunity.mcp.context.McpMeta;
import org.springframework.stereotype.Component;

/**
 * Seule classe d'outils : LECTURE SEULE des notes de frais (plus le PDF d'une note).
 * Perimetre : n2f user = ses notes ; n2f manager = ses notes + celles de son equipe, meme societe.
 * L'employe n'est jamais un parametre libre : il vient du JWT verifie (voir Access).
 */
@Component
public class ExpenseTools {

  private static final int PAGE = 100;
  private static final int MAX_PAGES = 20;
  private static final int MAX_EXPENSES = 50;

  private final AxelorClient axelor;
  private final Access access;

  public ExpenseTools(AxelorClient axelor, Access access) {
    this.axelor = axelor;
    this.access = access;
  }

  @McpTool(name = "list_my_expenses",
      description = "Liste MES notes de frais ayant au moins une ligne datee dans la periode : id, reference, date,"
          + " statut, montant TTC, devise.",
      annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false))
  public Map<String, Object> listMine(
      @McpToolParam(description = "Date de debut AAAA-MM-JJ") String from,
      @McpToolParam(description = "Date de fin incluse AAAA-MM-JJ") String to,
      McpMeta meta) {
    Caller c = access.current("list_my_expenses", meta);
    return listFor(c, Set.of(c.employeeId()), from, to);
  }

  @McpTool(name = "list_team_expenses",
      description = "Notes de frais des collaborateurs du manager connecte (meme societe). Reserve au role n2f manager."
          + " employeeId optionnel : doit faire partie de l'equipe (voir list_my_team).",
      annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false))
  public Map<String, Object> listTeam(
      @McpToolParam(description = "Date de debut AAAA-MM-JJ") String from,
      @McpToolParam(description = "Date de fin incluse AAAA-MM-JJ") String to,
      @McpToolParam(description = "Id d'un collaborateur de l'equipe", required = false) Long employeeId,
      McpMeta meta) {
    return teamFor(access.current("list_team_expenses", meta), employeeId, from, to);
  }

  @McpTool(name = "get_expense",
      description = "Detail d'UNE note (la mienne, ou d'un collaborateur pour un manager) : statut, totaux et lignes"
          + " (date, type de depense, TTC, TVA, commentaire). Echoue si la note est hors de mon perimetre.",
      annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false))
  public Map<String, Object> get(
      @McpToolParam(description = "Id de la note (champ id de list_my_expenses)") Long expenseId,
      McpMeta meta) {
    return detailFor(access.current("get_expense", meta), expenseId);
  }

  @McpTool(name = "list_attachments",
      description = "Liste les justificatifs (noms de fichiers) d'une ligne de note de frais de mon perimetre",
      annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false))
  public Object attachments(
      @McpToolParam(description = "Id de la ligne (champ id dans lines de get_expense)") Long expenseLineId,
      McpMeta meta) {
    return attachmentsFor(access.current("list_attachments", meta), expenseLineId);
  }

  @McpTool(name = "print_expense",
      description = "Genere le PDF (modele Axelor) d'une note de mon perimetre (la mienne, ou d'un collaborateur pour un"
          + " manager) et le renvoie en base64. A appeler par le code de l'agent pour envoyer le fichier a l'utilisateur :"
          + " ne jamais faire relire ce base64 par le LLM.",
      annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false, idempotentHint = true))
  public Map<String, Object> print(
      @McpToolParam(description = "Id de la note") Long expenseId, McpMeta meta) {
    return printFor(access.current("print_expense", meta), expenseId);
  }

  @McpTool(name = "list_my_team",
      description = "Moi-meme et, pour un manager, mes collaborateurs (meme societe). Jamais d'autres employes.",
      annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false))
  public Object team(@McpToolParam(description = "Partie du nom", required = false) String name, McpMeta meta) {
    return teamMembers(access.current("list_my_team", meta), name);
  }

  // ---- logique (package-private : testable sans McpMeta) ----

  Map<String, Object> teamFor(Caller c, Long employeeId, String from, String to) {
    if (!c.manager()) {
      throw new IllegalStateException("Reserve au role n2f manager.");
    }
    Set<Long> ids = employeeId == null ? c.scope() : Set.of(employeeId);
    if (!c.scope().containsAll(ids)) throw notYours();
    return listFor(c, ids, from, to);
  }

  Map<String, Object> listFor(Caller c, Set<Long> employeeIds, String from, String to) {
    if (!c.scope().containsAll(employeeIds)) throw notYours(); // defense en profondeur
    LocalDate f = parse(from);
    LocalDate t = parse(to);
    if (t.isBefore(f)) {
      throw new IllegalArgumentException("La date de fin precede la date de debut.");
    }
    if (ChronoUnit.DAYS.between(f, t) > 366) {
      throw new IllegalArgumentException("Periode trop longue (366 jours maximum).");
    }

    // 1) lignes des employes autorises dans la periode -> notes parentes
    String domain = "self.employee.id IN (" + inList(employeeIds) + ")"
        + " AND self.expenseDate >= :fromDate AND self.expenseDate <= :toDate";
    Map<Long, LocalDate> firstDate = new LinkedHashMap<>();
    int offset = 0;
    for (int page = 0; page < MAX_PAGES; page++) {
      Map<String, Object> ctx = new LinkedHashMap<>();
      ctx.put("fromDate", f.toString());
      ctx.put("toDate", t.toString());
      JsonNode res = axelor.search(LINE, domain, ctx, LINE_FIELDS, PAGE, offset);
      JsonNode data = res.path("data");
      if (!data.isArray() || data.size() == 0) break;
      for (JsonNode line : data) {
        long parent = parentId(line);
        if (parent == 0) continue;
        LocalDate d = lineDate(line);
        LocalDate known = firstDate.get(parent);
        if (!firstDate.containsKey(parent) || (d != null && (known == null || d.isBefore(known)))) {
          firstDate.put(parent, d);
        }
      }
      offset += data.size();
      if (data.size() < PAGE || offset >= res.path("total").asInt(offset)) break;
    }

    // 2) en-tete de chaque note, en reverifiant perimetre ET societe
    List<Map<String, Object>> expenses = new ArrayList<>();
    for (Map.Entry<Long, LocalDate> entry : firstDate.entrySet()) {
      if (expenses.size() >= MAX_EXPENSES) break;
      JsonNode expense;
      try {
        expense = axelor.fetch(EXPENSE, entry.getKey(), EXPENSE_FIELDS);
      } catch (AxelorException e) {
        if (isNotFound(e)) continue;
        throw e;
      }
      long owner = expense.path("employee").path("id").asLong(0);
      if (!employeeIds.contains(owner) || !inScope(c, expense)) continue;
      Map<String, Object> row = new LinkedHashMap<>();
      row.put("id", entry.getKey());
      row.put("reference", reference(expense));
      row.put("employeeId", owner);
      row.put("employeeName", expense.path("employee").path("name").asText(""));
      row.put("date", entry.getValue() == null ? null : entry.getValue().toString());
      row.put("status", statusLabel(expense.path("statusSelect").asInt(0)));
      row.put("inTaxTotal", expense.path("inTaxTotal").asText("0"));
      row.put("currency", currencyOf(expense));
      expenses.add(row);
    }
    expenses.sort(Comparator.comparing((Map<String, Object> r) -> Objects.toString(r.get("date"), "9999"))
        .thenComparingLong(r -> (Long) r.get("id")));

    Map<String, Object> result = new LinkedHashMap<>();
    result.put("from", f.toString());
    result.put("to", t.toString());
    result.put("count", expenses.size());
    result.put("truncated", firstDate.size() > MAX_EXPENSES);
    result.put("expenses", expenses);
    return result;
  }

  Map<String, Object> detailFor(Caller c, Long expenseId) {
    long id = required(expenseId, "expenseId");
    JsonNode expense = readableExpense(axelor, c, id);
    JsonNode data = axelor.search(LINE,
        "self.expense.id = :id OR self.generalExpense.id = :id OR self.kilometricExpense.id = :id",
        Map.of("id", id), LINE_FIELDS, PAGE, 0).path("data");

    List<Map<String, Object>> lines = new ArrayList<>();
    if (data.isArray()) {
      for (JsonNode l : data) {
        long lineOwner = l.path("employee").path("id").asLong(0);
        if (lineOwner != 0 && !c.canRead(lineOwner)) continue;
        LocalDate d = lineDate(l);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", l.path("id").asLong());
        row.put("date", d == null ? null : d.toString());
        row.put("product", label(l.path("expenseProduct")));
        row.put("totalAmount", l.path("totalAmount").asText("0"));
        row.put("totalTax", l.path("totalTax").asText("0"));
        row.put("comments", l.path("comments").asText(""));
        lines.add(row);
      }
    }
    lines.sort(Comparator.comparing((Map<String, Object> r) -> Objects.toString(r.get("date"), "9999"))
        .thenComparingLong(r -> (Long) r.get("id")));

    Map<String, Object> result = new LinkedHashMap<>();
    result.put("expenseId", id);
    result.put("reference", reference(expense));
    result.put("employeeId", expense.path("employee").path("id").asLong(0));
    result.put("status", statusLabel(expense.path("statusSelect").asInt(0)));
    result.put("exTaxTotal", expense.path("exTaxTotal").asText("0"));
    result.put("taxTotal", expense.path("taxTotal").asText("0"));
    result.put("inTaxTotal", expense.path("inTaxTotal").asText("0"));
    result.put("currency", currencyOf(expense));
    result.put("lineCount", lines.size());
    result.put("lines", lines);
    return result;
  }

  Object attachmentsFor(Caller c, Long lineId) {
    long id = required(lineId, "expenseLineId");
    readableLine(axelor, c, id);
    return plain(axelor.attachments(LINE, id));
  }

  Map<String, Object> printFor(Caller c, Long expenseId) {
    long id = required(expenseId, "expenseId");
    JsonNode expense = readableExpense(axelor, c, id);   // perimetre verifie AVANT la generation
    byte[] pdf = axelor.expensePdf(id);
    String ref = reference(expense);
    Map<String, Object> result = new LinkedHashMap<>();
    result.put("fileName", "note-de-frais-" + ref.replaceAll("^#+", "").replaceAll("[^A-Za-z0-9._-]", "_") + ".pdf");
    result.put("caption", ref + " | " + statusLabel(expense.path("statusSelect").asInt(0)) + " | "
        + expense.path("inTaxTotal").asText("0"));
    result.put("contentType", "application/pdf");
    result.put("contentBase64", Base64.getEncoder().encodeToString(pdf));
    return result;
  }

  Object teamMembers(Caller c, String name) {
    Map<String, Object> ctx = new LinkedHashMap<>();
    String domain = "self.id IN (" + inList(c.scope()) + ")";
    if (name != null && !name.isBlank()) {
      domain += " AND self.name LIKE :name";
      ctx.put("name", "%" + name.strip() + "%");
    }
    return plain(axelor.search("com.axelor.apps.hr.db.Employee", domain, ctx, List.of("id", "name"), 100, 0));
  }

  // ---- utilitaires ----

  private static LocalDate parse(String value) {
    try {
      return LocalDate.parse(value.trim());
    } catch (RuntimeException e) {
      throw new IllegalArgumentException("Dates invalides : utiliser le format AAAA-MM-JJ.");
    }
  }

  private static LocalDate lineDate(JsonNode line) {
    String s = line.path("expenseDate").asText("");
    try {
      return s.isBlank() ? null : LocalDate.parse(s.length() > 10 ? s.substring(0, 10) : s);
    } catch (DateTimeParseException e) {
      return null;
    }
  }

  private static String currencyOf(JsonNode expense) {
    JsonNode c = expense.path("currency");
    return c.path("code").asText(c.path("name").asText(""));
  }

  private static String label(JsonNode ref) {
    for (String field : List.of("name", "fullName", "code")) {
      String v = ref.path(field).asText("");
      if (!v.isBlank()) return v;
    }
    long id = ref.path("id").asLong(0);
    return id == 0 ? "-" : "article #" + id;
  }
}
