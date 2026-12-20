package com.softstream.mcp.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.softstream.mcp.axelor.AxelorClient;
import com.softstream.mcp.axelor.AxelorException;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springaicommunity.mcp.context.McpMeta;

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

  /**
   * Utilisateur Axelor appelant : transmis par l'agent dans _meta.userId (jamais fourni par le modele). Refus si
   * absent : un appel sans identite ne doit jamais retourner de donnees. Chaque module traduit ensuite cet utilisateur
   * selon ses besoins (fiche employe pour les notes de frais, etc.).
   */
  static long callerUserId(McpMeta meta) {
    return userIdFrom(meta == null ? null : meta.get("userId"));
  }

  static long userIdFrom(Object value) {
    if (value instanceof Number n && n.longValue() > 0) {
      return n.longValue();
    }
    throw new IllegalStateException("Identite de l'utilisateur absente : appel refuse.");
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
