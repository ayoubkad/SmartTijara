package com.smarttijara.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.OAuth2LoginAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class GoogleOAuthDisabledSecurityIntegrationTest {
    @Test
    void absentGoogleCredentialsPreserveStartupAndPrivateJwtApis() {
        new WebApplicationContextRunner()
                .withUserConfiguration(GoogleOAuthSecurityIntegrationTest.TestConfiguration.class)
                .withPropertyValues("smarttijara.oauth.google.client-id=", "smarttijara.oauth.google.client-secret=",
                        "smarttijara.oauth.google.frontend-url=http://localhost:3000")
                .run(context -> {
                    assertThat(context).hasNotFailed().doesNotHaveBean(ClientRegistrationRepository.class);
                    assertThat(context.getBean(SecurityFilterChain.class).getFilters())
                            .noneMatch(OAuth2LoginAuthenticationFilter.class::isInstance);
                    var mvc = MockMvcBuilders.webAppContextSetup(context.getSourceApplicationContext())
                            .apply(springSecurity()).build();
                    mvc.perform(get("/api/products")).andExpect(status().isUnauthorized());
                    mvc.perform(get("/api/conversations")).andExpect(status().isUnauthorized());
                });
    }
}
