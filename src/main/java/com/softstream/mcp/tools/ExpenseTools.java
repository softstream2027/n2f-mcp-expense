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

/** Notes de frais (en-tete). */
@Component
public class ExpenseTools {

  private final AxelorClient axelor;

  public ExpenseTools(AxelorClient axelor) {
    this.axelor = axelor;
  }

  @McpTool(name = "search_expenses", description = "Recherche des notes de frais",
      annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false))
  public Object search(
      @McpToolParam(description = "Id employe", required = false) Long employeeId,
      @McpToolParam(description = "Statut : 1 brouillon, 2 confirmee, 3 validee, 4 remboursee, 5 refusee, 6 annulee", required = false) Integer status,
      @McpToolParam(description = "Partie du numero de note", required = false) String reference,
      @McpToolParam(description = "Nombre max (100)", required = false) Integer limit,
      @McpToolParam(description = "Decalage de pagination", required = false) Integer offset) {
    List<String> where = new ArrayList<>();
    Map<String, Object> ctx = new LinkedHashMap<>();
    if (employeeId != null) { where.add("self.employee.id = :employeeId"); ctx.put("employeeId", employeeId); }
    if (status != null) { where.add("self.statusSelect = :status"); ctx.put("status", status); }
    if (reference != null && !reference.isBlank()) {
      where.add("self.expenseSeq LIKE :reference");
      ctx.put("reference", "%" + reference + "%");
    }
    return plain(axelor.search(EXPENSE, String.join(" AND ", where), ctx,
        EXPENSE_FIELDS, ToolSupport.limit(limit), offset == null ? 0 : Math.max(offset, 0)));
  }

  @McpTool(name = "get_expense", description = "Lit une note de frais avec sa version et ses lignes",
      annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false))
  public Map<String, Object> get(@McpToolParam(description = "Id de la note") Long id) {
    JsonNode expense = axelor.fetch(EXPENSE, required(id, "id"), EXPENSE_FIELDS);
    Map<String, Object> result = new LinkedHashMap<>();
    result.put("id", id);
    result.put("version", expense.path("version").asInt());
    result.put("expense", plain(expense));
    result.put("lines", plain(linesOf(id)));
    return result;
  }

  @McpTool(name = "create_expense", description = "Cree une note de frais en brouillon (apercu si confirm=false)",
      annotations = @McpTool.McpAnnotations(destructiveHint = false))
  public Map<String, Object> create(
      @McpToolParam(description = "Id employe") Long employeeId,
      @McpToolParam(description = "Id societe") Long companyId,
      @McpToolParam(description = "true pour ecrire") boolean confirm,
      @McpToolParam(description = "Id devise", required = false) Long currencyId) {
    Map<String, Object> data = new LinkedHashMap<>();
    putRef(data, "employee", required(employeeId, "employeeId"));
    putRef(data, "company", required(companyId, "companyId"));
    putRef(data, "currency", currencyId);
    data.put("statusSelect", DRAFT);
    if (!confirm) return preview("create_expense", data);
    JsonNode created = axelor.create(EXPENSE, data);
    return Map.of("expenseId", created.path("id").asLong(), "version", created.path("version").asInt());
  }

  @McpTool(name = "add_expense_lines", description = "Rattache des lignes a une note en brouillon",
      annotations = @McpTool.McpAnnotations(destructiveHint = false, idempotentHint = true))
  public Map<String, Object> addLines(
      @McpToolParam(description = "Id de la note") Long id,
      @McpToolParam(description = "Ids des lignes") List<Long> expenseLineIdList,
      @McpToolParam(description = "true pour ecrire") boolean confirm,
      @McpToolParam(description = "Version lue avec get_expense") Integer version) {
    JsonNode expense = axelor.fetch(EXPENSE, required(id, "id"), EXPENSE_FIELDS);
    requireDraft(expense);
    if (version == null || version != expense.path("version").asInt()) {
      throw new IllegalStateException("La note a change : la relire avec get_expense.");
    }
    if (expenseLineIdList == null || expenseLineIdList.isEmpty()) {
      throw new IllegalArgumentException("expenseLineIdList est vide.");
    }
    // Toutes les lignes sont controlees avant la premiere ecriture
    List<JsonNode> lines = new ArrayList<>();
    for (Long lineId : expenseLineIdList) {
      JsonNode line = axelor.fetch(LINE, required(lineId, "lineId"), LINE_FIELDS);
      long parent = parentId(line);
      if (parent != 0 && parent != id) {
        throw new IllegalStateException("La ligne " + lineId + " appartient deja a la note " + parent);
      }
      if (line.path("employee").path("id").asLong() != expense.path("employee").path("id").asLong()) {
        throw new IllegalStateException("La ligne " + lineId + " concerne un autre employe.");
      }
      lines.add(line);
    }
    if (!confirm) return preview("add_expense_lines", expenseLineIdList);
    for (JsonNode line : lines) {
      Map<String, Object> data = new LinkedHashMap<>();
      data.put("id", line.path("id").asLong());
      data.put("version", line.path("version").asInt());
      putRef(data, "expense", id);
      putRef(data, "generalExpense", id);
      axelor.update(LINE, line.path("id").asLong(), data);
    }

    JsonNode freshLines = linesOf(id);
    BigDecimal exTax = BigDecimal.ZERO;
    BigDecimal tax = BigDecimal.ZERO;
    BigDecimal inTax = BigDecimal.ZERO;
    for (JsonNode line : freshLines) {
      BigDecimal lineInTax = decimal(line, "totalAmount");
      BigDecimal lineTax = decimal(line, "totalTax");
      BigDecimal lineExTax = decimal(line, "untaxedAmount");
      if (lineExTax.compareTo(BigDecimal.ZERO) == 0) {
        lineExTax = lineInTax.subtract(lineTax);
      }
      exTax = exTax.add(lineExTax);
      tax = tax.add(lineTax);
      inTax = inTax.add(lineInTax);
    }
    JsonNode freshExpense = axelor.fetch(EXPENSE, id, EXPENSE_FIELDS);
    Map<String, Object> totals = new LinkedHashMap<>();
    totals.put("id", id);
    totals.put("version", freshExpense.path("version").asInt());
    totals.put("exTaxTotal", exTax);
    totals.put("taxTotal", tax);
    totals.put("inTaxTotal", inTax);
    axelor.update(EXPENSE, id, totals);

    return Map.of("expenseId", id, "attachedLineIds", expenseLineIdList,
        "exTaxTotal", exTax, "taxTotal", tax, "inTaxTotal", inTax);
  }

  @McpTool(name = "delete_expense", description = "Supprime une note en brouillon et sans ligne",
      annotations = @McpTool.McpAnnotations(destructiveHint = true))
  public Map<String, Object> delete(
      @McpToolParam(description = "Id de la note") Long id,
      @McpToolParam(description = "true pour supprimer") boolean confirm) {
    JsonNode expense = axelor.fetch(EXPENSE, required(id, "id"), EXPENSE_FIELDS);
    requireDraft(expense);
    if (!linesOf(id).isEmpty()) {
      throw new IllegalStateException("Supprimer d'abord les lignes de la note.");
    }
    if (!confirm) return preview("delete_expense", plain(expense));
    axelor.delete(EXPENSE, id, expense.path("version").asInt());
    return Map.of("deletedExpenseId", id);
  }

  private JsonNode linesOf(long expenseId) {
    JsonNode data = axelor.search(LINE,
        "self.expense.id = :id OR self.generalExpense.id = :id OR self.kilometricExpense.id = :id",
        Map.of("id", expenseId), LINE_FIELDS, 100, 0).path("data");
    return data.isArray() ? data : com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.arrayNode();
  }

  static long parentId(JsonNode line) {
    for (String field : List.of("expense", "generalExpense", "kilometricExpense")) {
      long id = line.path(field).path("id").asLong(0);
      if (id != 0) return id;
    }
    return 0;
  }

  private static BigDecimal decimal(JsonNode node, String field) {
    JsonNode value = node.path(field);
    if (value.isMissingNode() || value.isNull() || value.asText("").isBlank()) {
      return BigDecimal.ZERO;
    }
    try {
      return new BigDecimal(value.asText());
    } catch (NumberFormatException e) {
      return BigDecimal.ZERO;
    }
  }
}
