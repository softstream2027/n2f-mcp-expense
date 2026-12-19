package com.softstream.mcp.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.softstream.mcp.axelor.AxelorClient;
import com.softstream.mcp.axelor.AxelorException;
import com.softstream.mcp.tools.Access.Caller;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

final class ToolSupport {

  static final String EXPENSE = "com.axelor.apps.hr.db.Expense";
  static final String LINE = "com.axelor.apps.hr.db.ExpenseLine";

  static final List<String> EXPENSE_FIELDS = List.of("id", "expenseSeq", "statusSelect",
      "employee", "company", "currency", "exTaxTotal", "taxTotal", "inTaxTotal");
  static final List<String> LINE_FIELDS = List.of("id", "expenseDate", "expenseProduct",
      "totalAmount", "totalTax", "comments", "employee", "expense", "generalExpense", "kilometricExpense");

  /** Message unique pour "inexistante" et "hors perimetre" : on ne revele pas l'existence d'une note. */
  static final String NOT_YOURS = "Note de frais introuvable pour cet employe.";

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private ToolSupport() {}

  static Object plain(JsonNode node) {
    return MAPPER.convertValue(node, Object.class);
  }

  static long required(Long value, String name) {
    if (value == null || value <= 0) {
      throw new IllegalArgumentException(name + " est obligatoire.");
    }
    return value;
  }

  static long employeeIdFrom(Object value) {
    if (value instanceof Number n && n.longValue() > 0) {
      return n.longValue();
    }
    throw new IllegalStateException("Identite de l'employe absente : appel refuse.");
  }

  /** Liste d'ids pour IN (...) : uniquement des long calcules par le serveur, jamais du texte du LLM. */
  static String inList(Collection<Long> ids) {
    if (ids.isEmpty()) return "0";
    return ids.stream().map(id -> Long.toString(id)).collect(Collectors.joining(","));
  }

  // ---- controle d'acces (lecture) ----

  static IllegalArgumentException notYours() {
    return new IllegalArgumentException(NOT_YOURS);
  }

  static JsonNode fetchOrNotYours(AxelorClient axelor, String model, long id, List<String> fields) {
    try {
      return axelor.fetch(model, id, fields);
    } catch (AxelorException e) {
      if (isNotFound(e)) throw notYours();
      throw e;
    }
  }

  /** Employe dans le perimetre (soi / equipe) ET note de la societe de l'appelant. */
  static boolean inScope(Caller c, JsonNode expense) {
    long owner = expense.path("employee").path("id").asLong(0);
    long company = expense.path("company").path("id").asLong(0);
    return c.canRead(owner) && company == c.companyId();
  }

  static JsonNode readableExpense(AxelorClient axelor, Caller c, long expenseId) {
    JsonNode e = fetchOrNotYours(axelor, EXPENSE, expenseId, EXPENSE_FIELDS);
    if (!inScope(c, e)) throw notYours();
    return e;
  }

  static JsonNode readableLine(AxelorClient axelor, Caller c, long lineId) {
    JsonNode line = fetchOrNotYours(axelor, LINE, lineId, LINE_FIELDS);
    if (!c.canRead(line.path("employee").path("id").asLong(0))) throw notYours();
    long parent = parentId(line);
    if (parent != 0) readableExpense(axelor, c, parent);
    return line;
  }

  static long parentId(JsonNode line) {
    for (String field : List.of("expense", "generalExpense", "kilometricExpense")) {
      long id = line.path(field).path("id").asLong(0);
      if (id != 0) return id;
    }
    return 0;
  }

  static boolean isNotFound(AxelorException e) {
    return e.getMessage() != null && e.getMessage().toLowerCase(Locale.ROOT).contains("introuvable");
  }

  static String reference(JsonNode expense) {
    String seq = expense.path("expenseSeq").asText("");
    return seq.isBlank() ? "note-" + expense.path("id").asLong() : seq;
  }

  static String statusLabel(int status) {
    return switch (status) {
      case 1 -> "Brouillon";
      case 2 -> "Confirmee";
      case 3 -> "Validee";
      case 4 -> "Remboursee";
      case 5 -> "Refusee";
      case 6 -> "Annulee";
      default -> "Statut " + status;
    };
  }
}
