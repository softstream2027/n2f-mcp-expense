package com.softstream.mcp.expense;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.softstream.mcp.axelor.AxelorClient;
import com.softstream.mcp.axelor.UserCtx;
import com.softstream.mcp.expense.ExpenseService.Status;
import java.math.BigDecimal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class ExpenseServiceTest {

  private static final String URL = "http://axelor/ws/rest/com.axelor.apps.hr.db.Expense/search";
  private final UserCtx user = new UserCtx(42, "abc", "tok");
  private MockRestServiceServer server;
  private ExpenseService service;

  @BeforeEach
  void setUp() {
    RestClient.Builder builder = RestClient.builder();
    server = MockRestServiceServer.bindTo(builder).build();
    service = new ExpenseService(new AxelorClient(builder, "http://axelor"), "generalExpenseLineList");
  }

  @Test
  void countUsesUserSessionAndUserFilter() {
    server.expect(requestTo(URL))
        .andExpect(method(HttpMethod.POST))
        .andExpect(header("Cookie", "JSESSIONID=abc; CSRF-TOKEN=tok"))
        .andExpect(header("X-CSRF-Token", "tok"))
        .andExpect(jsonPath("$.data._domainContext.uid").value(42))
        .andExpect(jsonPath("$.data._domain").value(not(containsString("statusSelect"))))
        .andRespond(withSuccess("{\"status\":0,\"total\":3,\"data\":[{\"id\":1}]}", MediaType.APPLICATION_JSON));

    assertThat(service.count(user, null)).isEqualTo(3);
    server.verify();
  }

  @Test
  void countByStatusAddsStatusFilter() {
    server.expect(requestTo(URL))
        .andExpect(jsonPath("$.data._domain").value(containsString("statusSelect")))
        .andExpect(jsonPath("$.data._domainContext.st").value(3))
        .andRespond(withSuccess("{\"status\":0,\"total\":2,\"data\":[]}", MediaType.APPLICATION_JSON));

    assertThat(service.count(user, Status.VALIDATED)).isEqualTo(2);
  }

  @Test
  void totalSumsAmountsAndFlagsTruncation() {
    server.expect(requestTo(URL))
        .andRespond(withSuccess(
            "{\"status\":0,\"total\":900,\"data\":[{\"id\":1,\"inTaxTotal\":10.50},{\"id\":2,\"inTaxTotal\":\"4.25\"},{\"id\":3}]}",
            MediaType.APPLICATION_JSON));

    var res = service.total(user, null);
    assertThat(res.totalInclTax()).isEqualByComparingTo(new BigDecimal("14.75"));
    assertThat(res.count()).isEqualTo(900);
    assertThat(res.truncated()).isTrue();
  }

  @Test
  void recentMapsStatusAndClampsLimit() {
    server.expect(requestTo(URL))
        .andExpect(jsonPath("$.limit").value(20))
        .andRespond(withSuccess(
            "{\"status\":0,\"total\":1,\"data\":[{\"id\":7,\"statusSelect\":2,\"inTaxTotal\":99,\"createdOn\":\"2026-12-01T10:00:00\"}]}",
            MediaType.APPLICATION_JSON));

    var list = service.recent(user, 500);
    assertThat(list.expenses()).hasSize(1);
    assertThat(list.expenses().get(0).status()).isEqualTo("WAITING_VALIDATION");
  }

  @Test
  void axelorErrorsDoNotLeakDetails() {
    server.expect(requestTo(URL)).andRespond(withServerError());
    assertThatThrownBy(() -> service.count(user, null))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageNotContaining("abc")
        .hasMessageNotContaining("http");
  }

  @Test
  void statusParsingAcceptsFrenchAliasesAndRejectsUnknown() {
    assertThat(Status.parse("validée")).isEqualTo(Status.VALIDATED);
    assertThat(Status.parse("en attente")).isEqualTo(Status.WAITING_VALIDATION);
    assertThat(Status.parse("refused")).isEqualTo(Status.REFUSED);
    assertThat(Status.parse(null)).isNull();
    assertThatThrownBy(() -> Status.parse("nimporte")).isInstanceOf(IllegalArgumentException.class);
  }

  private static final String LINES_URL = "http://axelor/ws/rest/com.axelor.apps.hr.db.ExpenseLine/search";

  @Test
  void detailsReturnsLinesOfEachExpenseThroughTheListField() {
    server.expect(requestTo(URL))
        .andExpect(jsonPath("$.limit").value(2))
        .andRespond(withSuccess(
            "{\"status\":0,\"total\":6,\"data\":[{\"id\":65,\"statusSelect\":1,\"inTaxTotal\":93.85,\"createdOn\":\"2026-12-20T20:01:00\"}]}",
            MediaType.APPLICATION_JSON));
    server.expect(requestTo(LINES_URL))
        .andExpect(header("Cookie", "JSESSIONID=abc; CSRF-TOKEN=tok"))
        .andExpect(jsonPath("$.data._domain").value(org.hamcrest.Matchers.containsString("e.generalExpenseLineList")))
        .andExpect(jsonPath("$.data._domain").value(org.hamcrest.Matchers.containsString("e.employee.user.id = :uid")))
        .andExpect(jsonPath("$.data._domainContext.uid").value(42))
        .andExpect(jsonPath("$.data._domainContext.eid").value(65))
        .andRespond(withSuccess(
            "{\"status\":0,\"total\":1,\"data\":[{\"id\":501,\"expenseDate\":\"2026-12-19\",\"totalAmount\":93.85,"
                + "\"totalTax\":15.64,\"comments\":\"Café Central - déjeuner\",\"expenseProduct.name\":\"Restaurant\"}]}",
            MediaType.APPLICATION_JSON));

    var res = service.details(user, null, 2);

    assertThat(res.total()).isEqualTo(6);
    assertThat(res.expenses()).hasSize(1);
    var e = res.expenses().get(0);
    assertThat(e.status()).isEqualTo("DRAFT");
    assertThat(e.lines()).hasSize(1);
    assertThat(e.lines().get(0).category()).isEqualTo("Restaurant");
    assertThat(e.lines().get(0).amountInclTax()).isEqualByComparingTo(new BigDecimal("93.85"));
    server.verify();
  }

  @Test
  void detailsForOneExpenseFiltersOnItsIdAndStaysOwnedByUser() {
    server.expect(requestTo(URL))
        .andExpect(jsonPath("$.limit").value(1))
        .andExpect(jsonPath("$.data._domain").value(org.hamcrest.Matchers.containsString("self.id = :eid")))
        .andExpect(jsonPath("$.data._domain").value(org.hamcrest.Matchers.containsString("self.employee.user.id = :uid")))
        .andExpect(jsonPath("$.data._domainContext.eid").value(65))
        .andRespond(withSuccess("{\"status\":0,\"total\":1,\"data\":[{\"id\":65,\"statusSelect\":3,\"inTaxTotal\":10}]}",
            MediaType.APPLICATION_JSON));
    server.expect(requestTo(LINES_URL))
        .andRespond(withSuccess("{\"status\":0,\"total\":0,\"data\":[]}", MediaType.APPLICATION_JSON));

    var res = service.details(user, 65L, 10);

    assertThat(res.expenses().get(0).status()).isEqualTo("VALIDATED");
    assertThat(res.expenses().get(0).lines()).isEmpty();
  }
}
