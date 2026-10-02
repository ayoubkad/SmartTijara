package com.smarttijara.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.mock.env.MockEnvironment;

class SecurityConfigurationValidatorTest {
    private ApplicationContextRunner context(String secret, MockEnvironment environment) {
        GatewaySecurityProperties properties = mock(GatewaySecurityProperties.class);
        when(properties.internalApi()).thenReturn(
                new GatewaySecurityProperties.InternalApiProperties("X-Internal-Secret", secret));
        return new ApplicationContextRunner()
                .withBean(GatewaySecurityProperties.class, () -> properties)
                .withBean(org.springframework.core.env.Environment.class, () -> environment)
                .withBean(SecurityConfigurationValidator.class);
    }

    @Test
    void absentWeakAndPreviousPublicDefaultsPreventStartupWithoutDisclosingValues() {
        for (String secret : new String[]{"", "short-private-value", "a".repeat(40),
                "smarttijara-internal-service-secret-at-least-32-chars-2026!"}) {
            context(secret, new MockEnvironment()).run(application -> {
                assertThat(application).hasFailed();
                assertThat(application.getStartupFailure()).hasRootCauseMessage(
                        "SMARTTIJARA_INTERNAL_API_SECRET must be an explicit, non-default secret of at least 32 bytes.");
            });
        }
    }

    @Test
    void explicitSecretStartsWithSecureCookieDefault() {
        context("test-only-internal-service-secret-32-bytes", new MockEnvironment())
                .run(application -> assertThat(application).hasNotFailed());
    }

    @Test
    void productionCannotDisableSecureCookies() {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("smarttijara.security.auth-cookie-secure", "false");
        environment.setActiveProfiles("prod");
        context("test-only-internal-service-secret-32-bytes", environment).run(application -> {
            assertThat(application).hasFailed();
            assertThat(application.getStartupFailure())
                    .hasRootCauseMessage("Secure authentication cookies are required in production.");
        });
    }
}
