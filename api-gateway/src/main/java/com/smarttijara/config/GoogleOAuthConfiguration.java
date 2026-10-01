package com.smarttijara.config;

import com.smarttijara.security.TemporaryOAuth2AuthorizationRequestRepository;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.security.config.oauth2.client.CommonOAuth2Provider;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizedClientRepository;
import org.springframework.util.StringUtils;

@Configuration
@EnableConfigurationProperties(GoogleOAuthProperties.class)
public class GoogleOAuthConfiguration {
    @Bean
    @Conditional(GoogleCredentialsPresent.class)
    ClientRegistrationRepository googleClientRegistrationRepository(GoogleOAuthProperties properties) {
        return new InMemoryClientRegistrationRepository(CommonOAuth2Provider.GOOGLE.getBuilder("google")
                .clientId(properties.clientId())
                .clientSecret(properties.clientSecret())
                .scope("openid", "profile", "email")
                .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                .build());
    }

    @Bean
    TemporaryOAuth2AuthorizationRequestRepository googleAuthorizationRequestRepository() {
        return new TemporaryOAuth2AuthorizationRequestRepository();
    }

    @Bean
    OAuth2AuthorizedClientRepository identityOnlyAuthorizedClientRepository() {
        // Provider tokens are used only by Spring to verify identity during this request.
        return new OAuth2AuthorizedClientRepository() {
            @Override
            public <T extends OAuth2AuthorizedClient> T loadAuthorizedClient(
                    String id, Authentication principal, HttpServletRequest request) { return null; }

            @Override
            public void saveAuthorizedClient(OAuth2AuthorizedClient client, Authentication principal,
                    HttpServletRequest request, HttpServletResponse response) { }

            @Override
            public void removeAuthorizedClient(String id, Authentication principal,
                    HttpServletRequest request, HttpServletResponse response) { }
        };
    }

    static class GoogleCredentialsPresent implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return StringUtils.hasText(context.getEnvironment().getProperty("smarttijara.oauth.google.client-id"))
                    && StringUtils.hasText(context.getEnvironment().getProperty("smarttijara.oauth.google.client-secret"));
        }
    }
}
