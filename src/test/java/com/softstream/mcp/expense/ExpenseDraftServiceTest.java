package com.softstream.mcp.expense;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.softstream.mcp.axelor.AxelorClient;
import com.softstream.mcp.axelor.UserCtx;
import com.softstream.mcp.expense.ExpenseDraftService.DraftRequest;
import java.math.BigDecimal;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class ExpenseDraftServiceTest {

  private static final String BASE = "http://axelor";
  private static final String EXPENSE = BASE + "/ws/rest/com.axelor.apps.hr.db.Expense";
  private static final String FIELD = "generalExpenseLineList";

  private final UserCtx user = new UserCtx(42, "abc", "tok");
  private final DraftRequest req = new DraftRequest(
      LocalDate.now(), 12, new BigDecimal("12.50"), new BigDecimal("2.08"), "Café Central", "Déjeuner client");

  private MockRestServiceServer server;

  private ExpenseDraftService service(boolean writeEnabled) {
    RestClient.Builder builder = RestClient.builder();
    server = MockRestServiceServer.bindTo(builder).build();
    return new ExpenseDraftService(new AxelorClient(builder, BASE), writeEnabled, FIELD);
  }

  private void expectLookups() {
    server.expect(requestTo(BASE + "/ws/rest/com.axelor.apps.hr.db.Employee/search"))
        .andExpect(jsonPath("$.data._domainContext.uid").value(42))
        .andRespond(withSuccess("{\"status\":0,\"total\":1,\"data\":[{\"id\":9}]}", MediaType.APPLICATION_JSON));
    server.expect(requestTo(BASE + "/ws/rest/com.axelor.auth.db.User/search"))
        .andRespond(withSuccess("{\"status\":0,\"total\":1,\"data\":[{\"id\":42,\"activeCompany\":{\"id\":3}}]}",
            MediaType.APPLICATION_JSON));
  }

  private void expectExpenseCreatedWithNestedLine() {
    server.expect(requestTo(EXPENSE))
        .andExpect(method(HttpMethod.POST))
        .andExpect(header("X-CSRF-Token", "tok"))
        .andExpect(jsonPath("$.data.company.id").value(3))
        .andExpect(jsonPath("$.data.employee.id").value(9))
        .andExpect(jsonPath("$.data.statusSelect").value(1))
        .andExpect(jsonPath("$.data." + FIELD + "[0].expenseProduct.id").value(12))
        .andExpect(jsonPath("$.data." + FIELD + "[0].employee.id").value(9))
        .andExpect(jsonPath("$.data." + FIELD + "[0].totalAmount").value(12.5))
        .andRespond(withSuccess("{\"status\":0,\"data\":[{\"id\":123,\"version\":0}]}", MediaType.APPLICATION_JSON));
  }

  private void expectLinkCheck(int total) {
    server.expect(requestTo(EXPENSE + "/search"))
        .andExpect(jsonPath("$.data._domain").value(containsString("size(self." + FIELD + ")")))
        .andExpect(jsonPath("$.data._domainContext.id").value(123))
        .andRespond(withSuccess("{\"status\":0,\"total\":" + total + ",\"data\":[]}", MediaType.APPLICATION_JSON));
  }

  private void expectRemoveAll(boolean ok) {
    var exp = server.expect(requestTo(EXPENSE + "/removeAll"))
        .andExpect(jsonPath("$.records[0].id").value(123))
        .andExpect(jsonPath("$.records[0].version").value(0));
    if (ok) exp.andRespond(withSuccess("{\"status\":0}", MediaType.APPLICATION_JSON));
    else exp.andRespond(withServerError());
  }

  @Test
  void dryRunPreparesNestedPayloadWithoutWriting() {
    var svc = service(false);
    expectLookups();

    var res = svc.createDraft(user, req, new byte[] {1, 2, 3}, "image/jpeg");

    assertThat(res.dryRun()).isTrue();
    assertThat(res.expenseId()).isNull();
    assertThat(res.payload()).containsEntry("statusSelect", 1).containsKey(FIELD);
    server.verify(); // seulement les 2 lectures : aucun upload, aucune création
  }

  @Test
  void createsExpenseWithNestedLineAndVerifiesLink() {
    var svc = service(true);
    expectLookups();
    server.expect(requestTo(BASE + "/ws/files/upload"))
        .andExpect(header("Cookie", "JSESSIONID=abc; CSRF-TOKEN=tok"))
        .andExpect(header("X-File-Type", "image/jpeg"))
        .andRespond(withSuccess("{\"id\":77,\"fileName\":\"x.jpg\"}", MediaType.APPLICATION_JSON));
    server.expect(requestTo(EXPENSE))
        .andExpect(jsonPath("$.data." + FIELD + "[0].justificationMetaFile.id").value(77))
        .andExpect(jsonPath("$.data." + FIELD + "[0].expense").doesNotExist())
        .andRespond(withSuccess("{\"status\":0,\"data\":[{\"id\":123,\"version\":0}]}", MediaType.APPLICATION_JSON));
    expectLinkCheck(1);

    var res = svc.createDraft(user, req, new byte[] {1, 2, 3}, "image/jpeg");

    assertThat(res.dryRun()).isFalse();
    assertThat(res.expenseId()).isEqualTo(123);
    assertThat(res.justificationAttached()).isTrue();
    assertThat(res.message()).contains("n°123").contains("1 ligne");
    server.verify();
  }

  @Test
  void lineSilentlyDroppedByAxelorIsDetectedAndEmptyExpenseRemoved() {
    var svc = service(true);
    expectLookups();
    expectExpenseCreatedWithNestedLine();
    expectLinkCheck(0);
    expectRemoveAll(true);

    assertThatThrownBy(() -> svc.createDraft(user, req, null, "image/jpeg"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("rattachée")
        .hasMessageContaining(FIELD)
        .hasMessageContaining("supprimée");
    server.verify();
  }

  @Test
  void unknownListFieldMakesVerificationFailAndIsTreatedAsNotLinked() {
    var svc = service(true);
    expectLookups();
    expectExpenseCreatedWithNestedLine();
    server.expect(requestTo(EXPENSE + "/search")).andRespond(withServerError()); // JPQL : attribut inconnu
    expectRemoveAll(true);

    assertThatThrownBy(() -> svc.createDraft(user, req, null, "image/jpeg"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("supprimée");
  }

  @Test
  void failedCleanupTellsUserToDeleteManually() {
    var svc = service(true);
    expectLookups();
    expectExpenseCreatedWithNestedLine();
    expectLinkCheck(0);
    expectRemoveAll(false);

    assertThatThrownBy(() -> svc.createDraft(user, req, null, "image/jpeg"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("n°123")
        .hasMessageContaining("manuellement");
  }

  @Test
  void missingEmployeeIsReportedClearly() {
    var svc = service(true);
    server.expect(requestTo(BASE + "/ws/rest/com.axelor.apps.hr.db.Employee/search"))
        .andRespond(withSuccess("{\"status\":0,\"total\":0,\"data\":[]}", MediaType.APPLICATION_JSON));

    assertThatThrownBy(() -> svc.createDraft(user, req, null, "image/jpeg"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("employé");
  }

  @Test
  void invalidConfigAndRequestsAreRejected() {
    assertThatThrownBy(() -> new ExpenseDraftService(null, false, "x or 1=1"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new DraftRequest(LocalDate.now(), 1, new BigDecimal("-1"), null, null, null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new DraftRequest(LocalDate.now(), 1, new BigDecimal("10"), new BigDecimal("11"), null, null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new DraftRequest(LocalDate.now().plusDays(30), 1, new BigDecimal("10"), null, null, null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new DraftRequest(LocalDate.now(), 0, new BigDecimal("10"), null, null, null))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
