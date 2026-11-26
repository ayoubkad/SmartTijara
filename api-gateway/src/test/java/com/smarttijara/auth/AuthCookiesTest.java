package com.smarttijara.auth;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class AuthCookiesTest {
    @Test
    void defaultCookieIsSecureBehindTlsTerminatingProxyAndLogoutUsesSameAttributes() {
        MockHttpServletRequest internalHttpRequest = new MockHttpServletRequest();
        assertThat(internalHttpRequest.isSecure()).isFalse();
        assertThat(AuthCookies.issue("test-token", internalHttpRequest).toString())
                .contains("HttpOnly", "Secure", "SameSite=Lax", "Path=/", "Max-Age=43200");
        assertThat(AuthCookies.clear(internalHttpRequest).toString())
                .contains("HttpOnly", "Secure", "SameSite=Lax", "Path=/", "Max-Age=0");
    }

    @Test
    void plainHttpDevelopmentRequiresExplicitOptOut() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        assertThat(AuthCookies.issue("test-token", request, false).isSecure()).isFalse();
        request.setSecure(true);
        assertThat(AuthCookies.issue("test-token", request, false).isSecure()).isTrue();
        assertThat(AuthCookies.clear(request, false).isSecure()).isTrue();
    }
}
