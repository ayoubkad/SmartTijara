package com.smarttijara.config;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class AuthCookieSecurityValidatorTest {
    @Test
    void productionCannotDisableSecureCookies() {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("smarttijara.security.auth-cookie-secure", "false");
        environment.setActiveProfiles("prod");

        assertThatThrownBy(() -> new AuthCookieSecurityValidator(environment))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Secure authentication cookies are required in production.");
    }

    @Test
    void productionStaysSecureWhenThePropertyIsAbsent() {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("production");

        assertThatCode(() -> new AuthCookieSecurityValidator(environment)).doesNotThrowAnyException();
    }

    @Test
    void plainHttpDevelopmentCanOptOut() {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("smarttijara.security.auth-cookie-secure", "false");

        assertThatCode(() -> new AuthCookieSecurityValidator(environment)).doesNotThrowAnyException();
    }
}
