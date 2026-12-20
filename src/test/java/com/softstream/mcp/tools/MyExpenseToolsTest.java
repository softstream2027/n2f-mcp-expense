package com.softstream.mcp.tools;

import static com.softstream.mcp.tools.ToolSupport.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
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
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class MyExpenseToolsTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private final AxelorClient axelor = mock(AxelorClient.class);
  private final MyExpenseTools tools = new MyExpenseTools(axelor, mock(EmployeeDirectory.class));

  private static JsonNode json(String s) throws Exception {
    return MAPPER.readTree(s);
  }

  @Test
  void identiteAbsenteOuInvalideEstRefusee() {
    assertThrows(IllegalStateException.class, () -> userIdFrom(null));
    assertThrows(IllegalStateException.class, () -> userIdFrom(0));
    assertThrows(IllegalStateException.class, () -> userIdFrom("19"));
    assertEquals(19L, userIdFrom(19));
    assertEquals(19L, userIdFrom(19L));
  }

  @Test
  @SuppressWarnings("unchecked")
  void listeFiltreSurLEmployeDeLAppelantEtIgnoreLesNotesDUnAutre() throws Exception {
    when(axelor.search(eq(LINE), anyString(), anyMap(), anyList(), anyInt(), anyInt()))
        .thenReturn(json("{\"status\":0,\"total\":2,\"data\":["
            + "{\"id\":1,\"expenseDate\":\"2026-12-19\",\"expense\":{\"id\":5}},"
            + "{\"id\":2,\"expenseDate\":\"2026-12-20\",\"expense\":{\"id\":6}}]}"));
    when(axelor.fetch(eq(EXPENSE), eq(5L), anyList()))
        .thenReturn(json("{\"id\":5,\"expenseSeq\":\"#5\",\"statusSelect\":3,\"employee\":{\"id\":19},\"inTaxTotal\":\"100.00\"}"));
    when(axelor.fetch(eq(EXPENSE), eq(6L), anyList()))
        .thenReturn(json("{\"id\":6,\"statusSelect\":3,\"employee\":{\"id\":20}}"));

    Map<String, Object> result = tools.listFor(19L, "2026-12-01", "2026-12-31");

    ArgumentCaptor<Map<String, Object>> ctx = ArgumentCaptor.forClass(Map.class);
    verify(axelor).search(eq(LINE), anyString(), ctx.capture(), anyList(), anyInt(), anyInt());
    assertEquals(19L, ctx.getValue().get("employeeId"));
    List<Map<String, Object>> expenses = (List<Map<String, Object>>) result.get("expenses");
    assertEquals(1, expenses.size());
    assertEquals(Long.valueOf(5), expenses.get(0).get("id"));
    assertEquals("Validee", expenses.get(0).get("status"));
  }

  @Test
  void lignesRefuseesSiLaNoteAppartientAUnAutreEmploye() throws Exception {
    when(axelor.fetch(eq(EXPENSE), eq(6L), anyList())).thenReturn(json("{\"id\":6,\"employee\":{\"id\":20}}"));

    IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> tools.linesFor(19L, 6L));

    assertEquals(NOT_YOURS, e.getMessage());
    verify(axelor, never()).search(eq(LINE), anyString(), anyMap(), anyList(), anyInt(), anyInt());
  }

  @Test
  void noteInexistanteDonneLeMemeMessageQueNoteDUnAutre() {
    when(axelor.fetch(eq(EXPENSE), eq(99L), anyList()))
        .thenThrow(new AxelorException("Enregistrement introuvable : Expense 99"));

    IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> tools.linesFor(19L, 99L));

    assertEquals(NOT_YOURS, e.getMessage());
  }

  @Test
  @SuppressWarnings("unchecked")
  void lignesDeLaNoteDeLEmploye() throws Exception {
    when(axelor.fetch(eq(EXPENSE), eq(5L), anyList()))
        .thenReturn(json("{\"id\":5,\"expenseSeq\":\"#5\",\"statusSelect\":1,\"employee\":{\"id\":19}}"));
    when(axelor.search(eq(LINE), anyString(), anyMap(), anyList(), anyInt(), anyInt()))
        .thenReturn(json("{\"status\":0,\"data\":["
            + "{\"id\":2,\"expenseDate\":\"2026-12-20\",\"totalAmount\":\"20.00\",\"totalTax\":\"0\",\"expenseProduct\":{\"id\":43,\"name\":\"Repas\"}},"
            + "{\"id\":1,\"expenseDate\":\"2026-12-19\",\"totalAmount\":\"80.00\",\"totalTax\":\"0\",\"expenseProduct\":{\"id\":44}}]}"));

    Map<String, Object> result = tools.linesFor(19L, 5L);

    List<Map<String, Object>> lines = (List<Map<String, Object>>) result.get("lines");
    assertEquals(2, lines.size());
    assertEquals(Long.valueOf(1), lines.get(0).get("id"));
    assertEquals("article #44", lines.get(0).get("product"));
    assertEquals("Repas", lines.get(1).get("product"));
  }
}
