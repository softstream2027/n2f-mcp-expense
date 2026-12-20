package com.softstream.mcp.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class InternalKeyFilterTest {

  private final InternalKeyFilter filter = new InternalKeyFilter("secret-key");

  @Test
  void rejectsMissingOrWrongKey() throws Exception {
    var noKey = new MockHttpServletResponse();
    filter.doFilter(new MockHttpServletRequest(), noKey, new MockFilterChain());
    assertThat(noKey.getStatus()).isEqualTo(401);

    var req = new MockHttpServletRequest();
    req.addHeader("X-Internal-Key", "wrong");
    var wrong = new MockHttpServletResponse();
    var chain = new MockFilterChain();
    filter.doFilter(req, wrong, chain);
    assertThat(wrong.getStatus()).isEqualTo(401);
    assertThat(chain.getRequest()).isNull();
  }

  @Test
  void acceptsCorrectKey() throws Exception {
    var req = new MockHttpServletRequest();
    req.addHeader("X-Internal-Key", "secret-key");
    var chain = new MockFilterChain();
    filter.doFilter(req, new MockHttpServletResponse(), chain);
    assertThat(chain.getRequest()).isNotNull();
  }
}
