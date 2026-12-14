package com.softstream.mcp.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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
}
