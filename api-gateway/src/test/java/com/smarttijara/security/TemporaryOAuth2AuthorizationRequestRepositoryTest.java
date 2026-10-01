package com.smarttijara.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Collections;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;

class TemporaryOAuth2AuthorizationRequestRepositoryTest {
    private final TemporaryOAuth2AuthorizationRequestRepository repository = new TemporaryOAuth2AuthorizationRequestRepository();

    @Test
    void storesTemporaryStateAndNonceForFiveMinutesOnly() {
        var request = new MockHttpServletRequest();
        repository.saveAuthorizationRequest(authorizationRequest(), request, new MockHttpServletResponse());
        var session = (MockHttpSession) request.getSession(false);
        request.setParameter("state", "expected-state");

        assertThat(session.getMaxInactiveInterval()).isEqualTo(300);
        OAuth2AuthorizationRequest saved = repository.loadAuthorizationRequest(request);
        assertThat(saved.getState()).isEqualTo("expected-state");
        assertThat(saved.<String>getAttribute("nonce")).isEqualTo("expected-nonce");
    }

    @Test
    void wrongStateReturnsNoAuthorizationRequestAndRemovalInvalidatesHandshake() {
        var request = new MockHttpServletRequest();
        repository.saveAuthorizationRequest(authorizationRequest(), request, new MockHttpServletResponse());
        var session = (MockHttpSession) request.getSession(false);
        request.setParameter("state", "attacker-state");

        assertThat(repository.removeAuthorizationRequest(request, new MockHttpServletResponse())).isNull();
        assertThat(session.isInvalid()).isTrue();
    }

    @Test
    void validCallbackConsumesAuthorizationRequestAndDestroysSession() {
        var request = new MockHttpServletRequest();
        repository.saveAuthorizationRequest(authorizationRequest(), request, new MockHttpServletResponse());
        var session = (MockHttpSession) request.getSession(false);
        request.setParameter("state", "expected-state");

        assertThat(repository.removeAuthorizationRequest(request, new MockHttpServletResponse())).isNotNull();
        assertThat(session.isInvalid()).isTrue();
        assertThat(repository.removeAuthorizationRequest(request, new MockHttpServletResponse())).isNull();
    }

    @Test
    void absoluteExpiryCannotBeExtendedByAccessingHandshakeSession() {
        var request = new MockHttpServletRequest();
        repository.saveAuthorizationRequest(authorizationRequest(), request, new MockHttpServletResponse());
        var session = (MockHttpSession) request.getSession(false);
        String timestampKey = Collections.list(session.getAttributeNames()).stream()
                .filter(key -> session.getAttribute(key) instanceof Long).findFirst().orElseThrow();
        session.setAttribute(timestampKey, System.currentTimeMillis() - 301_000L);
        request.setParameter("state", "expected-state");

        assertThat(repository.loadAuthorizationRequest(request)).isNull();
        assertThat(session.isInvalid()).isTrue();
    }

    @Test
    void inspectingUnauthenticatedRequestDoesNotCreateSession() {
        var request = new MockHttpServletRequest();
        assertThat(repository.loadAuthorizationRequest(request)).isNull();
        assertThat(request.getSession(false)).isNull();
    }

    private static OAuth2AuthorizationRequest authorizationRequest() {
        return OAuth2AuthorizationRequest.authorizationCode().authorizationUri("https://accounts.google.com/o/oauth2/v2/auth")
                .clientId("test-client").redirectUri("http://localhost:8080/login/oauth2/code/google")
                .state("expected-state").attributes(attributes -> attributes.put("nonce", "expected-nonce")).build();
    }
}
