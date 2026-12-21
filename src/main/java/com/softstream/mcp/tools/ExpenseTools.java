package com.softstream.mcp.tools;

import com.softstream.mcp.axelor.UserCtx;
import com.softstream.mcp.expense.ExpenseService;
import com.softstream.mcp.expense.ExpenseService.AmountTotal;
import com.softstream.mcp.expense.ExpenseService.ExpenseDetailsList;
import com.softstream.mcp.expense.ExpenseService.ExpenseList;
import com.softstream.mcp.expense.ExpenseService.Status;
import org.springaicommunity.mcp.annotation.McpMeta;
import org.springaicommunity.mcp.annotation.McpTool;
import org.springaicommunity.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

/**
 * Tools en lecture seule. L'identité vient de _meta (renseigné par l'agent), jamais d'un argument du LLM.
 */
@Component
public class ExpenseTools {

  public record ExpenseCount(long count, String status) {}

  private static final String STATUSES =
      "DRAFT (brouillon), WAITING_VALIDATION (en attente de validation), VALIDATED (validée), "
          + "REFUSED (refusée), CANCELED (annulée)";

  private final ExpenseService service;

  public ExpenseTools(ExpenseService service) {
    this.service = service;
  }

  @McpTool(name = "countMyExpenses",
      description = "Retourne le nombre total de notes de frais de l'utilisateur connecté (société active uniquement), tous statuts confondus")
  public ExpenseCount countMyExpenses(McpMeta meta) {
    return new ExpenseCount(service.count(UserCtx.from(meta), null), "ALL");
  }

  @McpTool(name = "countMyExpensesByStatus",
      description = "Retourne le nombre de notes de frais de l'utilisateur connecté (société active uniquement) pour un statut donné")
  public ExpenseCount countMyExpensesByStatus(
      McpMeta meta,
      @McpToolParam(description = "Statut : " + STATUSES, required = true) String status) {
    Status st = Status.parse(status);
    if (st == null) throw new IllegalArgumentException("Statut requis : " + STATUSES);
    return new ExpenseCount(service.count(UserCtx.from(meta), st), st.name());
  }

  @McpTool(name = "totalMyExpenses",
      description = "Retourne le montant total TTC des notes de frais de l'utilisateur connecté (société active uniquement), "
          + "éventuellement limité à un statut. Le champ truncated indique un total partiel.")
  public AmountTotal totalMyExpenses(
      McpMeta meta,
      @McpToolParam(description = "Statut optionnel : " + STATUSES, required = false) String status) {
    return service.total(UserCtx.from(meta), Status.parse(status));
  }

  @McpTool(name = "listMyRecentExpenses",
      description = "Liste les notes de frais les plus récentes de l'utilisateur connecté (société active uniquement) "
          + "(identifiant, statut, montant TTC, date de création), sans le détail des lignes. "
          + "Le champ total donne le nombre total de notes de l'utilisateur.")
  public ExpenseList listMyRecentExpenses(
      McpMeta meta,
      @McpToolParam(description = "Nombre de notes à retourner, entre 1 et 20 (10 par défaut)", required = false)
      Integer limit) {
    return service.recent(UserCtx.from(meta), limit == null ? 10 : limit);
  }

  @McpTool(name = "getMyExpenseDetails",
      description = "Retourne le détail des notes de frais de l'utilisateur connecté (société active uniquement) avec leurs LIGNES "
          + "(date, catégorie, montant TTC, TVA, commentaire). Sans expenseId : les notes les plus récentes ; "
          + "avec expenseId : cette note uniquement.")
  public ExpenseDetailsList getMyExpenseDetails(
      McpMeta meta,
      @McpToolParam(description = "Identifiant de la note (optionnel)", required = false) Long expenseId,
      @McpToolParam(description = "Nombre de notes si expenseId est absent, entre 1 et 10 (5 par défaut)",
          required = false) Integer limit) {
    return service.details(UserCtx.from(meta), expenseId, limit == null ? 5 : limit);
  }
}
