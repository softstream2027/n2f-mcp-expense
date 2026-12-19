package com.softstream.mcp.tools;

import static com.softstream.mcp.tools.ToolSupport.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.softstream.mcp.axelor.AxelorClient;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springaicommunity.mcp.annotation.McpTool;
import org.springaicommunity.mcp.annotation.McpToolParam;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * PDF d'une note de frais, genere par Axelor (rapport BIRT). Execute l'action d'impression d'Axelor (nom configure dans
 * AXELOR_EXPENSE_PRINT_ACTION), lit le lien du rapport dans la reponse, telecharge le fichier avec la session Axelor.
 * Outil destine au code de l'agent (appel direct) : il n'est pas dans la liste des outils exposes au modele.
 */
@Component
public class PrintTools {

  private static final Logger LOG = LoggerFactory.getLogger(PrintTools.class);
  private static final int MAX_BYTES = 10 * 1024 * 1024;

  private final AxelorClient axelor;
  private final String printAction;

  public PrintTools(AxelorClient axelor, @Value("${axelor.expense-print-action:}") String printAction) {
    this.axelor = axelor;
    this.printAction = printAction;
  }

  @McpTool(name = "print_expense",
      description = "Genere le PDF (modele Axelor) d'une note de frais et le renvoie en base64. Reserve au code de l'agent",
      annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false, idempotentHint = true))
  public Map<String, Object> print(@McpToolParam(description = "Id de la note") Long expenseId) {
    long id = required(expenseId, "expenseId");
    if (printAction == null || printAction.isBlank()) {
      throw new IllegalStateException("AXELOR_EXPENSE_PRINT_ACTION n'est pas configure.");
    }
    axelor.fetch(EXPENSE, id, EXPENSE_FIELDS); // erreur claire si la note n'existe pas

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
    Map<String, Object> result = new LinkedHashMap<>();
    result.put("fileName", "note-de-frais-" + id + ".pdf");
    result.put("contentType", "application/pdf");
    result.put("contentBase64", Base64.getEncoder().encodeToString(pdf));
    return result;
  }

  /** Premier texte de la reponse qui ressemble a un lien de rapport (action html : view.views[].name). */
  static String reportLink(JsonNode node) {
    if (node == null) return null;
    if (node.isTextual()) {
      String s = node.asText();
      return s.contains("files/report") || s.toLowerCase().contains(".pdf") ? s : null;
    }
    for (JsonNode child : node) {
      String found = reportLink(child);
      if (found != null) return found;
    }
    return null;
  }

  private static String abbreviate(String s) {
    return s.length() > 400 ? s.substring(0, 400) + "..." : s;
  }
}
