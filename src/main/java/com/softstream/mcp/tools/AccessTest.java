package com.softstream.mcp.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.softstream.mcp.axelor.AxelorClient;
import com.softstream.mcp.tools.Access.Caller;
import java.util.Set;
import org.junit.jupiter.api.Test;

class AccessTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String EMPLOYEE = "com.axelor.apps.hr.db.Employee";
  private static final String USER = "com.axelor.auth.db.User";

  private final AxelorClient axelor = mock(AxelorClient.class);
  private final Access access = new Access(axelor, false);

  private static JsonNode json(String s) throws Exception {
    return MAPPER.readTree(s);
  }

  private void employeeWithUser(boolean blocked) throws Exception {
    when(axelor.fetch(eq(EMPLOYEE), eq(19L), anyList())).thenReturn(json("{\"id\":19,\"user\":{\"id\":5}}"));
    when(axelor.fetch(eq(USER), eq(5L), anyList()))
        .thenReturn(json("{\"id\":5,\"blocked\":" + blocked + ",\"activeCompany\":{\"id\":7}}"));
  }

  @Test
  void sansAucunRoleN2fAccesRefuse() throws Exception {
    employeeWithUser(false);
    when(axelor.search(eq(USER), anyString(), anyMap(), anyList(), anyInt(), anyInt()))
        .thenReturn(json("{\"data\":[]}"));
    assertThrows(IllegalStateException.class, () -> access.resolve(19));
  }

  @Test
  void utilisateurBloqueRefuse() throws Exception {
    employeeWithUser(true);
    assertThrows(IllegalStateException.class, () -> access.resolve(19));
  }

  @Test
  void employeSansUtilisateurRefuse() throws Exception {
    when(axelor.fetch(eq(EMPLOYEE), eq(19L), anyList())).thenReturn(json("{\"id\":19}"));
    assertThrows(IllegalStateException.class, () -> access.resolve(19));
  }

  @Test
  void appelSansJwtNiMetaAutoriseEstRefuse() {
    assertThrows(IllegalStateException.class, () -> access.current("t", null));
  }

  @Test
  void managerRecoitSonEquipe() throws Exception {
    employeeWithUser(false);
    when(axelor.search(eq(USER), anyString(), anyMap(), anyList(), anyInt(), anyInt()))
        .thenReturn(json("{\"data\":[{\"id\":5}]}"));
    when(axelor.search(eq(EMPLOYEE), anyString(), anyMap(), anyList(), anyInt(), anyInt()))
        .thenReturn(json("{\"data\":[{\"id\":21,\"user\":{\"id\":8}}]}"), json("{\"data\":[]}"));
    Caller c = access.resolve(19);
    assertTrue(c.manager());
    assertEquals(Set.of(19L, 21L), c.scope());
    assertEquals(7L, c.companyId());
  }

  @Test
  void roleUserSeulDonneUnPerimetreReduitAuSoi() throws Exception {
    employeeWithUser(false);
    // 2 requetes "manager" vides, puis "user" trouve
    when(axelor.search(eq(USER), anyString(), anyMap(), anyList(), anyInt(), anyInt()))
        .thenReturn(json("{\"data\":[]}"), json("{\"data\":[]}"), json("{\"data\":[{\"id\":5}]}"));
    Caller c = access.resolve(19);
    assertFalse(c.manager());
    assertEquals(Set.of(19L), c.scope());
  }
}
