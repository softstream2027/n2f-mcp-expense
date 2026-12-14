package com.softstream.mcp.tools;

import static com.softstream.mcp.tools.ToolSupport.*;

import com.softstream.mcp.axelor.AxelorClient;
import java.util.List;
import java.util.Map;
import org.springaicommunity.mcp.annotation.McpTool;
import org.springaicommunity.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

/** Referentiels : permet a l'agent de trouver les ids au lieu de les inventer. */
@Component
public class ReferenceTools {

  private final AxelorClient axelor;

  public ReferenceTools(AxelorClient axelor) {
    this.axelor = axelor;
  }

  @McpTool(name = "search_employees", description = "Trouve un employe par son nom",
      annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false))
  public Object employees(@McpToolParam(description = "Partie du nom") String name) {
    return find("com.axelor.apps.hr.db.Employee", "self.name LIKE :name", name, List.of("id", "name"));
  }

  @McpTool(name = "search_expense_products", description = "Liste les categories (produits) de frais",
      annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false))
  public Object products(@McpToolParam(description = "Partie du nom", required = false) String name) {
    return find("com.axelor.apps.base.db.Product", "self.expense = true AND self.name LIKE :name",
        name, List.of("id", "name", "code"));
  }

  @McpTool(name = "search_currencies", description = "Trouve une devise par son code (TND, EUR...)",
      annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false))
  public Object currencies(@McpToolParam(description = "Code") String code) {
    return find("com.axelor.apps.base.db.Currency", "self.code LIKE :name", code, List.of("id", "code", "name"));
  }

  @McpTool(name = "search_payment_modes", description = "Trouve un mode de paiement Axelor par son nom",
      annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false))
  public Object paymentModes(@McpToolParam(description = "Nom ou partie du nom") String name) {
    return find("com.axelor.apps.account.db.PaymentMode", "self.name LIKE :name", name,
        List.of("id", "name", "code"));
  }

  private Object find(String model, String domain, String text, List<String> fields) {
    String like = "%" + (text == null ? "" : text) + "%";
    return plain(axelor.search(model, domain, Map.of("name", like), fields, 30, 0));
  }
}
