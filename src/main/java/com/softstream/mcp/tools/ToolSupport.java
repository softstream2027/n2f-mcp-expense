package com.softstream.mcp.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.softstream.mcp.axelor.AxelorClient;
import com.softstream.mcp.axelor.AxelorException;
import com.softstream.mcp.tools.Access.Caller;
import java.time.LocalDate;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

final class ToolSupport {

  static final String EXPENSE = "com.axelor.apps.hr.db.Expense";
  static final String LINE = "com.axelor.apps.hr.db.ExpenseLine";
  static final int DRAFT = 1;

  static final List<String> EXPENSE_FIELDS = List.of("id", "expenseSeq", "statusSelect",
      "employee", "company", "currency", "exTaxTotal", "taxTotal", "inTaxTotal");
  static final List<String> LINE_FIELDS = List.of("id", "expenseDate", "expenseProduct",
      "totalAmount", "totalTax", "untaxedAmount", "comments", "employee", "currency", "paymentMode",
      "expense", "generalExpense", "kilometricExpense", "justificationMetaFile", "version");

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

  static String date(String value) {
    return LocalDate.parse(value).toString();
  }

  static void putRef(Map<String, Object> data, String field, Long id) {
    if (id != null) data.put(field, Map.of("id", id));
  }

  static void requireDraft(JsonNode expense) {
    if (expense.path("statusSelect").asInt() != DRAFT) {
      throw new IllegalStateException("Operation refusee : la note de frais n'est pas en brouillon.");
    }
  }

  static Map<String, Object> preview(String action, Object details) {
    Map<String, Object> result = new LinkedHashMap<>();
    result.put("preview", true);
    result.put("action", action);
    result.put("details", details);
    result.put("message", "Rien n'a ete modifie. Relancer avec confirm=true apres accord de l'utilisateur.");
    return result;
  }

  static int limit(Integer value) {
    return value == null || value <= 0 ? 20 : Math.min(value, 100);
  }

  /** Message unique pour "inexistante" et "appartient a un autre" : on ne revele pas l'existence d'une note. */
  static final String NOT_YOURS = "Note de frais introuvable pour cet employe.";

  /** Convert a verified JWT employeeId claim to a strictly positive integer. */
  static long employeeIdFrom(Object value) {
    if (value instanceof Number n && n.longValue() > 0) {
      long id = n.longValue();
      if (n.doubleValue() == id) return id;
    }
    throw new IllegalStateException("Identite de l'utilisateur absente : appel refuse.");
  }

  /** Format trusted numeric IDs for Axelor's domain syntax; reject empty or invalid scopes. */
  static String inList(Collection<Long> ids) {
    if (ids == null || ids.isEmpty() || ids.stream().anyMatch(id -> id == null || id <= 0)) {
      throw new IllegalArgumentException("Perimetre employe invalide.");
    }
    return ids.stream().sorted().map(String::valueOf).collect(Collectors.joining(","));
  }

  static IllegalArgumentException notYours() {
    return new IllegalArgumentException(NOT_YOURS);
  }

  /** Resolve the expense parent across Axelor's three expense-line relations. */
  static long parentId(JsonNode line) {
    for (String field : List.of("expense", "generalExpense", "kilometricExpense")) {
      long id = line.path(field).path("id").asLong(0);
      if (id > 0) return id;
    }
    return 0;
  }

  /** Require both an authorized employee and the caller's active company. */
  static boolean inScope(Caller caller, JsonNode expense) {
    long employeeId = expense.path("employee").path("id").asLong(0);
    long companyId = expense.path("company").path("id").asLong(0);
    return caller != null && caller.canRead(employeeId) && companyId > 0 && companyId == caller.companyId();
  }

  static JsonNode readableExpense(AxelorClient axelor, Caller caller, long expenseId) {
    JsonNode expense;
    try {
      expense = axelor.fetch(EXPENSE, expenseId, EXPENSE_FIELDS);
    } catch (AxelorException e) {
      if (isNotFound(e)) throw notYours();
      throw e;
    }
    if (!inScope(caller, expense)) throw notYours();
    return expense;
  }

  static JsonNode readableLine(AxelorClient axelor, Caller caller, long lineId) {
    JsonNode line;
    try {
      line = axelor.fetch(LINE, lineId, LINE_FIELDS);
    } catch (AxelorException e) {
      if (isNotFound(e)) throw notYours();
      throw e;
    }
    long ownerId = line.path("employee").path("id").asLong(0);
    long expenseId = parentId(line);
    if (expenseId == 0 || (ownerId > 0 && !caller.canRead(ownerId))) throw notYours();
    readableExpense(axelor, caller, expenseId);
    return line;
  }

  /** La note, uniquement si elle appartient a cet employe ; sinon la meme erreur qu'une note inexistante. */
  static JsonNode ownedExpense(AxelorClient axelor, long employeeId, long expenseId) {
    JsonNode expense;
    try {
      expense = axelor.fetch(EXPENSE, expenseId, EXPENSE_FIELDS);
    } catch (AxelorException e) {
      if (isNotFound(e)) {
        throw new IllegalArgumentException(NOT_YOURS);
      }
      throw e;
    }
    if (expense.path("employee").path("id").asLong(0) != employeeId) {
      throw new IllegalArgumentException(NOT_YOURS);
    }
    return expense;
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
