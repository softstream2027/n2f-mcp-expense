package com.softstream.mcp.tools;

import static com.softstream.mcp.tools.ToolSupport.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.softstream.mcp.axelor.AxelorClient;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springaicommunity.mcp.annotation.McpTool;
import org.springaicommunity.mcp.annotation.McpToolParam;
import org.springaicommunity.mcp.context.McpMeta;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * PDF d'une note de frais, genere par Axelor (rapport BIRT). Reserve au code de l'agent (appel direct avec l'id
 * utilisateur dans _meta) : refuse sans identite et refuse toute note qui n'appartient pas a cet employe.
 */
@Component
public class PrintTools {

  private static final Logger LOG = LoggerFactory.getLogger(PrintTools.class);
  private static final int MAX_BYTES = 10 * 1024 * 1024;

  private final AxelorClient axelor;
  private final EmployeeDirectory directory;
  private final String printAction;

  public PrintTools(AxelorClient axelor, EmployeeDirectory directory,
      @Value("${axelor.expense-print-action:}") String printAction) {
    this.axelor = axelor;
    this.directory = directory;
    this.printAction = printAction;
  }

  @McpTool(name = "print_expense",
      description = "Genere le PDF (modele Axelor) d'une note de l'employe connecte et le renvoie en base64. Reserve au code de l'agent",
      annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false, idempotentHint = true))
  public Map<String, Object> print(
      @McpToolParam(description = "Id de la note") Long expenseId, McpMeta meta) {
    long employeeId = directory.employeeIdOf(callerUserId(meta));
    long id = required(expenseId, "expenseId");
    if (printAction == null || printAction.isBlank()) {
      throw new IllegalStateException("AXELOR_EXPENSE_PRINT_ACTION n'est pas configure.");
    }
    JsonNode expense = ownedExpense(axelor, employeeId, id);

    JsonNode response = axelor.action(printAction.trim(), EXPENSE, id);
    String link = reportLink(response);
    if (link == null) {
      LOG.warn("print_expense : aucun lien de rapport dans la reponse Axelor : {}", abbreviate(response.toString()));
      throw new IllegalStateException("Lien du rapport introuvable dans la reponse Axelor.");
    }
    byte[] pdf = axelor.download(link);
    boolean isPdf = pdf.length > 4 && pdf[0] == '%' && pdf[1] == 'P' && pdf[2] == 'D' && pdf[3] == 'F';
    if (!isPdf) {
      LOG.warn("print_expense : le fichier telecharge n'est pas un PDF (lien : {})", abbreviate(link));
      throw new IllegalStateException("Le fichier genere par Axelor n'est pas un PDF.");
    }
    if (pdf.length > MAX_BYTES) {
      throw new IllegalStateException("PDF trop volumineux (10 Mo maximum).");
    }

    String ref = reference(expense);
    Map<String, Object> result = new LinkedHashMap<>();
    result.put("fileName", "note-de-frais-" + ref.replaceAll("^#+", "").replaceAll("[^A-Za-z0-9._-]", "_") + ".pdf");
    result.put("caption", ref + " | " + statusLabel(expense.path("statusSelect").asInt(0)) + " | "
        + expense.path("inTaxTotal").asText("0"));
    result.put("contentType", "application/pdf");
    result.put("contentBase64", Base64.getEncoder().encodeToString(pdf));
    return result;
  }

  /** Meilleur candidat de lien dans la reponse (action html : view.views[].name), par ordre de priorite. */
  static String reportLink(JsonNode node) {
    List<String> texts = new ArrayList<>();
    collect(node, texts);
    for (String marker : List.of("files/report", "/content/download", "download")) {
      for (String s : texts) {
        if (s.contains(marker)) return s;
      }
    }
    for (String s : texts) {
      if (s.toLowerCase().contains(".pdf") && (s.contains("/") || s.contains("?"))) return s;
    }
    return null;
  }

  private static void collect(JsonNode node, List<String> out) {
    if (node == null) return;
    if (node.isTextual()) {
      out.add(node.asText());
      return;
    }
    for (JsonNode child : node) collect(child, out);
  }

  private static String abbreviate(String s) {
    return s.length() > 400 ? s.substring(0, 400) + "..." : s;
  }
}
