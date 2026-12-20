package com.softstream.mcp.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.softstream.mcp.axelor.AxelorClient;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class EmployeeDirectoryTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private final AxelorClient axelor = mock(AxelorClient.class);
  private final EmployeeDirectory directory = new EmployeeDirectory(axelor);

  private void employees(String data) throws Exception {
    when(axelor.search(eq(EmployeeDirectory.EMPLOYEE), anyString(), anyMap(), anyList(), anyInt(), anyInt()))
        .thenReturn(MAPPER.readTree("{\"status\":0,\"data\":" + data + "}"));
  }

  @Test
  @SuppressWarnings("unchecked")
  void resoutLEmployeParUtilisateurEtMetEnCache() throws Exception {
    employees("[{\"id\":19,\"name\":\"Admin Test\"}]");

    assertEquals(19L, directory.employeeIdOf(1L));
    assertEquals(19L, directory.employeeIdOf(1L));

    ArgumentCaptor<Map<String, Object>> ctx = ArgumentCaptor.forClass(Map.class);
    verify(axelor, times(1)).search(eq(EmployeeDirectory.EMPLOYEE), anyString(), ctx.capture(), anyList(), anyInt(), anyInt());
    assertEquals(1L, ctx.getValue().get("userId"));
  }

  @Test
  void utilisateurSansFicheEmployeEstRefuse() throws Exception {
    employees("[]");
    IllegalStateException e = assertThrows(IllegalStateException.class, () -> directory.employeeIdOf(2L));
    assertEquals(EmployeeDirectory.NO_EMPLOYEE, e.getMessage());
  }

  @Test
  void plusieursFichesSontRefusees() throws Exception {
    employees("[{\"id\":1,\"name\":\"A\"},{\"id\":2,\"name\":\"B\"}]");
    assertThrows(IllegalStateException.class, () -> directory.employeeIdOf(3L));
  }
}
