package com.softstream.mcp.tools;

import static com.softstream.mcp.tools.ToolSupport.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.softstream.mcp.axelor.AxelorClient;
import com.softstream.mcp.axelor.AxelorException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Ancienne implementation conservee pour ses tests de logique. Les outils MCP exposes utilisent Access et le JWT
 * verifie via ExpenseTools ; cette classe n'est volontairement pas un bean Spring.
 */
class MyExpenseTools {

  private static final int PAGE = 100;
  private static final int MAX_PAGES = 20;
  private static final int MAX_EXPENSES = 50;

  private final AxelorClient axelor;

  MyExpenseTools(AxelorClient axelor) {
    this.axelor = axelor;
  }

  // ---- logique conservee pour les tests de regression ----

  Map<String, Object> listFor(long employeeId, String from, String to) {
    LocalDate f = parse(from);
    LocalDate t = parse(to);
    if (t.isBefore(f)) {
      throw new IllegalArgumentException("La date de fin precede la date de debut.");
    }
    if (ChronoUnit.DAYS.between(f, t) > 366) {
      throw new IllegalArgumentException("Periode trop longue (366 jours maximum).");
    }

    // 1) lignes de l'employe dans la periode -> notes parentes (et date de la 1re ligne de la periode)
    Map<Long, LocalDate> firstDate = new LinkedHashMap<>();
    int offset = 0;
    for (int page = 0; page < MAX_PAGES; page++) {
      Map<String, Object> ctx = new LinkedHashMap<>();
      ctx.put("employeeId", employeeId);
      ctx.put("fromDate", f.toString());
      ctx.put("toDate", t.toString());
      JsonNode res = axelor.search(LINE,
          "self.employee.id = :employeeId AND self.expenseDate >= :fromDate AND self.expenseDate <= :toDate",
          ctx, LINE_FIELDS, PAGE, offset);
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

    // 2) en-tete de chaque note, en reverifiant le proprietaire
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
      if (expense.path("employee").path("id").asLong(0) != employeeId) continue;
      Map<String, Object> row = new LinkedHashMap<>();
      row.put("id", entry.getKey());
      row.put("reference", reference(expense));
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

  Map<String, Object> linesFor(long employeeId, Long expenseId) {
    long id = required(expenseId, "expenseId");
    JsonNode expense = ownedExpense(axelor, employeeId, id);
    JsonNode data = axelor.search(LINE,
        "self.expense.id = :id OR self.generalExpense.id = :id OR self.kilometricExpense.id = :id",
        Map.of("id", id), LINE_FIELDS, PAGE, 0).path("data");

    List<Map<String, Object>> lines = new ArrayList<>();
    if (data.isArray()) {
      for (JsonNode l : data) {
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
    result.put("status", statusLabel(expense.path("statusSelect").asInt(0)));
    result.put("lineCount", lines.size());
    result.put("lines", lines);
    return result;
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

  /** Nom lisible d'une reference Axelor (le champ nom depend du modele : name, fullName ou code). */
  private static String label(JsonNode ref) {
    for (String field : List.of("name", "fullName", "code")) {
      String v = ref.path(field).asText("");
      if (!v.isBlank()) return v;
    }
    long id = ref.path("id").asLong(0);
    return id == 0 ? "-" : "article #" + id;
  }
}
