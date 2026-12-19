package com.softstream.mcp.axelor;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** Garde-fou : si quelqu'un ajoute une methode d'ecriture a AxelorClient, ce test echoue. */
class AxelorClientReadOnlyTest {

  @Test
  void clientNExposeQueDeLaLecture() {
    Set<String> publicMethods = Arrays.stream(AxelorClient.class.getDeclaredMethods())
        .filter(m -> Modifier.isPublic(m.getModifiers()))
        .map(Method::getName)
        .collect(Collectors.toSet());
    assertEquals(Set.of("search", "fetch", "attachments", "expensePdf"), publicMethods);
  }

  @Test
  void leLienDuRapportEstTrouveDansLaReponseDeLAction() throws Exception {
    var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
    var response = mapper.readTree("{\"status\":0,\"data\":[{\"view\":{\"views\":[{\"name\":\"ws/files/report/abc.pdf?x=1\"}]}}]}");
    assertEquals("ws/files/report/abc.pdf?x=1", AxelorClient.reportLink(response));
    assertEquals(null, AxelorClient.reportLink(mapper.readTree("{\"status\":0,\"data\":[]}")));
  }
}
