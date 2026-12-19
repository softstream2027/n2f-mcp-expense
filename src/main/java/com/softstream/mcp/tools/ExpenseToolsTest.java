package com.softstream.mcp.tools;

import static com.softstream.mcp.tools.ToolSupport.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.softstream.mcp.axelor.AxelorClient;
import com.softstream.mcp.axelor.AxelorException;
import com.softstream.mcp.tools.Access.Caller;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ExpenseToolsTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final long COMPANY = 7;

  private final AxelorClient axelor = mock(AxelorClient.class);
  private final ExpenseTools tools = new ExpenseTools(axelor, mock(Access.class));

  private final Caller user = new Caller(1, 19, COMPANY, false, Set.of(19L));
  private final Caller manager = new Caller(2, 30, COMPANY, true, Set.of(30L, 19L));

  private static JsonNode json(String s) throws Exception {
    return MAPPER.readTree(s);
  }

  private void expenseExists(long id, long employee, long company, int status) throws Exception {
    when(axelor.fetch(eq(EXPENSE), eq(id), anyList())).thenReturn(json("{\"id\":" + id + ",\"expenseSeq\":\"#" + id
        + "\",\"statusSelect\":" + status + ",\"employee\":{\"id\":" + employee + "},\"company\":{\"id\":" + company
        + "},\"inTaxTotal\":\"100.00\"}"));
  }

  @Test
  void identiteAbsenteOuInvalideEstRefusee() {
    assertThrows(IllegalStateException.class, () -> employeeIdFrom(null));
    assertThrows(IllegalStateException.class, () -> employeeIdFrom(0));
    assertThrows(IllegalStateException.class, () -> employeeIdFrom("19"));
    assertEquals(19L, employeeIdFrom(19));
  }

  @Test
  void userNeLitPasLaNoteDUnAutre() throws Exception {
    expenseExists(6, 20, COMPANY, 3);
    IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> tools.detailFor(user, 6L));
    assertEquals(NOT_YOURS, e.getMessage());
    verify(axelor, never()).search(eq(LINE), anyString(), anyMap(), anyList(), anyInt(), anyInt());
  }

  @Test
  void noteInexistanteDonneLeMemeMessage() {
    when(axelor.fetch(eq(EXPENSE), eq(99L), anyList()))
        .thenThrow(new AxelorException("Enregistrement introuvable : Expense 99"));
    IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> tools.detailFor(user, 99L));
    assertEquals(NOT_YOURS, e.getMessage());
  }

  @Test
  void managerLitLaNoteDUnSubordonneDeSaSociete() throws Exception {
    expenseExists(5, 19, COMPANY, 1);
    when(axelor.search(eq(LINE), anyString(), anyMap(), anyList(), anyInt(), anyInt()))
        .thenReturn(json("{\"status\":0,\"data\":[{\"id\":1,\"expenseDate\":\"2026-12-19\","
            + "\"employee\":{\"id\":19},\"totalAmount\":\"80.00\",\"expenseProduct\":{\"id\":44}}]}"));
    assertEquals(1, tools.detailFor(manager, 5L).get("lineCount"));
  }

  @Test
  void managerNeLitPasUneNoteDUneAutreSociete() throws Exception {
    expenseExists(5, 19, 8, 1);
    assertThrows(IllegalArgumentException.class, () -> tools.detailFor(manager, 5L));
    verify(axelor, never()).search(eq(LINE), anyString(), anyMap(), anyList(), anyInt(), anyInt());
  }

  @Test
  void managerNeLitPasLaNoteDunEmployeHorEquipe() throws Exception {
    expenseExists(8, 55, COMPANY, 1);
    assertThrows(IllegalArgumentException.class, () -> tools.detailFor(manager, 8L));
  }

  @Test
  void userNePeutPasListerLEquipe() {
    assertThrows(IllegalStateException.class, () -> tools.teamFor(user, null, "2026-12-01", "2026-12-31"));
    verify(axelor, never()).search(anyString(), anyString(), anyMap(), anyList(), anyInt(), anyInt());
  }

  @Test
  void managerNePeutPasCibleUnEmployeHorEquipe() {
    IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
        () -> tools.teamFor(manager, 99L, "2026-12-01", "2026-12-31"));
    assertEquals(NOT_YOURS, e.getMessage());
  }

  @Test
  @SuppressWarnings("unchecked")
  void listeFiltreSurLePerimetreEtLaSociete() throws Exception {
    when(axelor.search(eq(LINE), anyString(), anyMap(), anyList(), anyInt(), anyInt()))
        .thenReturn(json("{\"status\":0,\"total\":3,\"data\":["
            + "{\"id\":1,\"expenseDate\":\"2026-12-19\",\"expense\":{\"id\":5}},"
            + "{\"id\":2,\"expenseDate\":\"2026-12-20\",\"expense\":{\"id\":6}},"
            + "{\"id\":3,\"expenseDate\":\"2026-12-21\",\"expense\":{\"id\":7}}]}"));
    expenseExists(5, 19, COMPANY, 3);  // ok
    expenseExists(6, 20, COMPANY, 3);  // employe hors perimetre -> ignore
    expenseExists(7, 19, 8, 3);        // autre societe -> ignore

    Map<String, Object> result = tools.listFor(user, Set.of(19L), "2026-12-01", "2026-12-31");

    ArgumentCaptor<String> domain = ArgumentCaptor.forClass(String.class);
    verify(axelor).search(eq(LINE), domain.capture(), anyMap(), anyList(), anyInt(), anyInt());
    assertTrue(domain.getValue().contains("self.employee.id IN (19)"));
    List<Map<String, Object>> rows = (List<Map<String, Object>>) result.get("expenses");
    assertEquals(1, rows.size());
    assertEquals(5L, rows.get(0).get("id"));
    assertEquals("Validee", rows.get(0).get("status"));
  }

  @Test
  void listeRefuseUnPerimetreSuperieurAuScope() {
    assertThrows(IllegalArgumentException.class,
        () -> tools.listFor(user, Set.of(19L, 20L), "2026-12-01", "2026-12-31"));
  }

  @Test
  void justificatifsDeLaLigneDUnAutreRefuses() throws Exception {
    when(axelor.fetch(eq(LINE), eq(77L), anyList()))
        .thenReturn(json("{\"id\":77,\"employee\":{\"id\":20}}"));
    assertThrows(IllegalArgumentException.class, () -> tools.attachmentsFor(user, 77L));
    verify(axelor, never()).attachments(anyString(), anyLong());
  }

  @Test
  void annuaireLimiteAuPerimetre() throws Exception {
    when(axelor.search(anyString(), anyString(), anyMap(), anyList(), anyInt(), anyInt()))
        .thenReturn(json("{\"data\":[]}"));
    tools.teamMembers(user, null);
    ArgumentCaptor<String> domain = ArgumentCaptor.forClass(String.class);
    verify(axelor).search(anyString(), domain.capture(), anyMap(), anyList(), anyInt(), anyInt());
    assertEquals("self.id IN (19)", domain.getValue());
  }

  @Test
  void impressionRefuseeHorPerimetreSansGenererLePdf() throws Exception {
    expenseExists(6, 20, COMPANY, 3);
    assertThrows(IllegalArgumentException.class, () -> tools.printFor(user, 6L));
    verify(axelor, never()).expensePdf(anyLong());
  }

  @Test
  void managerImprimeLaNoteDUnSubordonne() throws Exception {
    expenseExists(5, 19, COMPANY, 3);
    when(axelor.expensePdf(5L)).thenReturn("%PDF-1.4 test".getBytes());
    Map<String, Object> r = tools.printFor(manager, 5L);
    assertEquals("note-de-frais-5.pdf", r.get("fileName"));
    assertEquals("application/pdf", r.get("contentType"));
    assertEquals("#5 | Validee | 100.00", r.get("caption"));
  }
}
