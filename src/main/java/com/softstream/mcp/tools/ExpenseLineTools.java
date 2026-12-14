package com.softstream.mcp.tools;

import static com.softstream.mcp.tools.ToolSupport.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.softstream.mcp.axelor.AxelorClient;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springaicommunity.mcp.annotation.McpTool;
import org.springaicommunity.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

/** Lignes de frais generales. */
@Component
public class ExpenseLineTools {

  private final AxelorClient axelor;

  public ExpenseLineTools(AxelorClient axelor) {
    this.axelor = axelor;
  }

  @McpTool(name = "search_expense_lines", description = "Recherche des lignes de frais (utile pour detecter les doublons)",
      annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false))
  public Object search(
      @McpToolParam(description = "Id employe", required = false) Long employeeId,
      @McpToolParam(description = "Date min YYYY-MM-DD", required = false) String from,
      @McpToolParam(description = "Date max YYYY-MM-DD", required = false) String to,
      @McpToolParam(description = "Montant TTC exact", required = false) BigDecimal amount,
      @McpToolParam(description = "Nombre max (100)", required = false) Integer limit,
      @McpToolParam(description = "Decalage de pagination", required = false) Integer offset) {
    List<String> where = new ArrayList<>();
    Map<String, Object> ctx = new LinkedHashMap<>();
    if (employeeId != null) { where.add("self.employee.id = :employeeId"); ctx.put("employeeId", employeeId); }
    if (from != null) { where.add("self.expenseDate >= :fromDate"); ctx.put("fromDate", date(from)); }
    if (to != null) { where.add("self.expenseDate <= :toDate"); ctx.put("toDate", date(to)); }
    if (amount != null) { where.add("self.totalAmount = :amount"); ctx.put("amount", amount); }
    return plain(axelor.search(LINE, String.join(" AND ", where), ctx, LINE_FIELDS,
        ToolSupport.limit(limit), offset == null ? 0 : Math.max(offset, 0)));
  }

  @McpTool(name = "get_expense_line", description = "Lit une ligne de frais",
      annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false))
  public Object get(@McpToolParam(description = "Id de la ligne") Long id) {
    return plain(axelor.fetch(LINE, required(id, "id"), LINE_FIELDS));
  }

  @McpTool(name = "create_expense_line", description = "Cree une ligne de frais (apercu si confirm=false)",
      annotations = @McpTool.McpAnnotations(destructiveHint = false))
  public Map<String, Object> create(
      @McpToolParam(description = "Id employe") Long employeeId,
      @McpToolParam(description = "Date YYYY-MM-DD") String expenseDate,
      @McpToolParam(description = "Id du produit de frais") Long expenseProductId,
      @McpToolParam(description = "Montant TTC") BigDecimal totalAmount,
      @McpToolParam(description = "true pour ecrire") boolean confirm,
      @McpToolParam(description = "Montant TVA", required = false) BigDecimal totalTax,
      @McpToolParam(description = "Commentaire", required = false) String comments,
      @McpToolParam(description = "Id devise", required = false) Long currencyId,
      @McpToolParam(description = "Id mode de paiement", required = false) Long paymentModeId,
      @McpToolParam(description = "Seul 'general' est gere", required = false) String expenseLineType,
      @McpToolParam(description = "Accepte pour compatibilite, non utilise", required = false) Long companyId) {
    if (expenseLineType != null && !"general".equalsIgnoreCase(expenseLineType)) {
      throw new IllegalArgumentException("Seules les lignes 'general' sont gerees.");
    }
    Map<String, Object> data = new LinkedHashMap<>();
    putRef(data, "employee", required(employeeId, "employeeId"));
    putRef(data, "expenseProduct", required(expenseProductId, "expenseProductId"));
    data.put("expenseDate", date(expenseDate));
    amounts(data, totalAmount, totalTax);
    if (comments != null) data.put("comments", comments);
    putRef(data, "currency", currencyId);
    putRef(data, "paymentMode", paymentModeId);
    if (!confirm) return preview("create_expense_line", data);
    JsonNode created = axelor.create(LINE, data);
    return Map.of("expenseLineId", created.path("id").asLong());
  }

  @McpTool(name = "update_expense_line", description = "Modifie une ligne dont la note est en brouillon",
      annotations = @McpTool.McpAnnotations(destructiveHint = true, idempotentHint = true))
  public Map<String, Object> update(
      @McpToolParam(description = "Id de la ligne") Long id,
      @McpToolParam(description = "true pour ecrire") boolean confirm,
      @McpToolParam(description = "Date YYYY-MM-DD", required = false) String expenseDate,
      @McpToolParam(description = "Id produit", required = false) Long expenseProductId,
      @McpToolParam(description = "Montant TTC", required = false) BigDecimal totalAmount,
      @McpToolParam(description = "Montant TVA", required = false) BigDecimal totalTax,
      @McpToolParam(description = "Commentaire", required = false) String comments) {
    JsonNode line = editable(id);
    Map<String, Object> data = new LinkedHashMap<>();
    data.put("id", id);
    data.put("version", line.path("version").asInt());
    if (expenseDate != null) data.put("expenseDate", date(expenseDate));
    putRef(data, "expenseProduct", expenseProductId);
    if (totalAmount != null || totalTax != null) {
      amounts(data,
          totalAmount != null ? totalAmount : new BigDecimal(line.path("totalAmount").asText("0")),
          totalTax != null ? totalTax : new BigDecimal(line.path("totalTax").asText("0")));
    }
    if (comments != null) data.put("comments", comments);
    if (!confirm) return preview("update_expense_line", data);
    axelor.update(LINE, id, data);
    return Map.of("expenseLineId", id, "updated", true);
  }

  @McpTool(name = "delete_expense_line", description = "Supprime une ligne dont la note est en brouillon",
      annotations = @McpTool.McpAnnotations(destructiveHint = true))
  public Map<String, Object> delete(
      @McpToolParam(description = "Id de la ligne") Long id,
      @McpToolParam(description = "true pour supprimer") boolean confirm) {
    JsonNode line = editable(id);
    if (!confirm) return preview("delete_expense_line", plain(line));
    axelor.delete(LINE, id, line.path("version").asInt());
    return Map.of("deletedExpenseLineId", id);
  }

  private JsonNode editable(Long id) {
    JsonNode line = axelor.fetch(LINE, required(id, "id"), LINE_FIELDS);
    long parent = ExpenseTools.parentId(line);
    if (parent != 0) requireDraft(axelor.fetch(EXPENSE, parent, EXPENSE_FIELDS));
    return line;
  }

  private static void amounts(Map<String, Object> data, BigDecimal total, BigDecimal tax) {
    BigDecimal vat = tax == null ? BigDecimal.ZERO : tax;
    if (total == null || total.signum() <= 0 || vat.signum() < 0 || vat.compareTo(total) > 0) {
      throw new IllegalArgumentException("Montants invalides : TTC > 0 et 0 <= TVA <= TTC.");
    }
    data.put("totalAmount", total);
    data.put("totalTax", vat);
    data.put("untaxedAmount", total.subtract(vat));
  }
}
