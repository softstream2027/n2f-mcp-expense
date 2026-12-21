package com.softstream.mcp.axelor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class UserScopeServiceTest {

  private static final String USER = "http://axelor/ws/rest/com.axelor.auth.db.User/search";
  private static final String COMPANY = "http://axelor/ws/rest/com.axelor.apps.base.db.Company/search";

  private final UserCtx user = new UserCtx(42, "abc", "tok");
  private MockRestServiceServer server;
  private UserScopeService scope;

  @BeforeEach
  void setUp() {
    RestClient.Builder b = RestClient.builder();
    server = MockRestServiceServer.bindTo(b).build();
    scope = new UserScopeService(new AxelorClient(b, "http://axelor"));
  }

  @Test
  void returnsActiveCompanyAndItsCurrency() {
    server.expect(requestTo(USER)).andRespond(withSuccess(
        "{\"status\":0,\"total\":1,\"data\":[{\"id\":42,\"activeCompany\":{\"id\":3}}]}", MediaType.APPLICATION_JSON));
    server.expect(requestTo(COMPANY)).andRespond(withSuccess(
        "{\"status\":0,\"total\":1,\"data\":[{\"id\":3,\"currency\":{\"id\":5}}]}", MediaType.APPLICATION_JSON));

    var c = scope.activeCompany(user);
    assertThat(c.id()).isEqualTo(3);
    assertThat(c.currencyId()).isEqualTo(5);
  }

  @Test
  void missingCurrencyDoesNotFail() {
    server.expect(requestTo(USER)).andRespond(withSuccess(
        "{\"status\":0,\"total\":1,\"data\":[{\"id\":42,\"activeCompany\":{\"id\":3}}]}", MediaType.APPLICATION_JSON));
    server.expect(requestTo(COMPANY)).andRespond(withServerError());

    var c = scope.activeCompany(user);
    assertThat(c.id()).isEqualTo(3);
    assertThat(c.currencyId()).isNull();
  }

  @Test
  void userWithoutActiveCompanyIsRejected() {
    server.expect(requestTo(USER)).andRespond(withSuccess(
        "{\"status\":0,\"total\":1,\"data\":[{\"id\":42}]}", MediaType.APPLICATION_JSON));
    assertThatThrownBy(() -> scope.activeCompanyId(user))
        .isInstanceOf(IllegalStateException.class).hasMessageContaining("société active");
  }
}
