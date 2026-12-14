package com.softstream.mcp.tools;

import static com.softstream.mcp.tools.ToolSupport.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.softstream.mcp.axelor.AxelorClient;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springaicommunity.mcp.annotation.McpTool;
import org.springaicommunity.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

/** Justificatifs des lignes de frais. */
@Component
public class AttachmentTools {

  private static final String DMS = "com.axelor.dms.db.DMSFile";

  private final AxelorClient axelor;

  public AttachmentTools(AxelorClient axelor) {
    this.axelor = axelor;
  }

  @McpTool(name = "list_attachments", description = "Liste les justificatifs d'une ligne de frais",
      annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false))
  public Object list(@McpToolParam(description = "Id de la ligne") Long expenseLineId) {
    return plain(axelor.attachments(LINE, required(expenseLineId, "expenseLineId")));
  }

  @McpTool(name = "add_expense_line_attachment",
      description = "Ajoute un justificatif PDF, JPEG ou PNG (10 Mo max). A appeler par le code de l'agent : ne pas faire ecrire le base64 par le LLM",
      annotations = @McpTool.McpAnnotations(destructiveHint = false))
  public Map<String, Object> add(
      @McpToolParam(description = "Id de la ligne") Long expenseLineId,
      @McpToolParam(description = "Nom du fichier") String fileName,
      @McpToolParam(description = "Contenu encode en base64") String contentBase64) {
    JsonNode line = editable(expenseLineId);
    Receipt receipt = Receipt.of(fileName, contentBase64);
    long metaFileId = axelor.upload(receipt.fileName(), receipt.contentType(), receipt.bytes());
    axelor.attach(LINE, expenseLineId, metaFileId);

    Map<String, Object> result = new LinkedHashMap<>();
    result.put("expenseLineId", expenseLineId);
    result.put("metaFileId", metaFileId);
    // Champ "Justificatif" d'Axelor : rempli seulement s'il est vide
    if (line.path("justificationMetaFile").path("id").asLong(0) == 0) {
      JsonNode fresh = axelor.fetch(LINE, expenseLineId, LINE_FIELDS);
      axelor.update(LINE, expenseLineId, Map.of("id", expenseLineId,
          "version", fresh.path("version").asInt(),
          "justificationMetaFile", Map.of("id", metaFileId)));
      result.put("setAsJustification", true);
    }
    return result;
  }

  @McpTool(name = "delete_attachment", description = "Supprime un justificatif d'une ligne en brouillon",
      annotations = @McpTool.McpAnnotations(destructiveHint = true))
  public Map<String, Object> delete(
      @McpToolParam(description = "Id de la ligne") Long expenseLineId,
      @McpToolParam(description = "Id du fichier retourne par list_attachments") Long attachmentId,
      @McpToolParam(description = "true pour supprimer") boolean confirm) {
    editable(expenseLineId);
    required(attachmentId, "attachmentId");
    boolean belongs = false;
    for (JsonNode file : axelor.attachments(LINE, expenseLineId)) {
      belongs |= file.path("id").asLong() == attachmentId;
    }
    if (!belongs) throw new IllegalArgumentException("Ce fichier n'est pas rattache a cette ligne.");
    if (!confirm) return preview("delete_attachment", Map.of("attachmentId", attachmentId));
    JsonNode file = axelor.fetch(DMS, attachmentId, List.of("id", "fileName"));
    axelor.delete(DMS, attachmentId, file.path("version").asInt());
    return Map.of("deletedAttachmentId", attachmentId);
  }

  private JsonNode editable(Long lineId) {
    JsonNode line = axelor.fetch(LINE, required(lineId, "expenseLineId"), LINE_FIELDS);
    long parent = ExpenseTools.parentId(line);
    if (parent != 0) requireDraft(axelor.fetch(EXPENSE, parent, EXPENSE_FIELDS));
    return line;
  }
}
