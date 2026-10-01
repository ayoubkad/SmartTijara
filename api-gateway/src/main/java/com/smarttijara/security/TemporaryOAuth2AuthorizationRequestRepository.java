package com.smarttijara.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.security.oauth2.client.web.AuthorizationRequestRepository;
import org.springframework.security.oauth2.client.web.HttpSessionOAuth2AuthorizationRequestRepository;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;

/** Temporary state/nonce storage only. This session never authenticates API requests. */
public final class TemporaryOAuth2AuthorizationRequestRepository
        implements AuthorizationRequestRepository<OAuth2AuthorizationRequest> {
    private final HttpSessionOAuth2AuthorizationRequestRepository delegate =
            new HttpSessionOAuth2AuthorizationRequestRepository();
    private static final String CREATED_AT = TemporaryOAuth2AuthorizationRequestRepository.class.getName() + ".created";
    private static final long MAX_AGE_MILLIS = 300_000;

    @Override
    public OAuth2AuthorizationRequest loadAuthorizationRequest(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        Object created = session == null ? null : session.getAttribute(CREATED_AT);
        if (!(created instanceof Long started) || System.currentTimeMillis() - started > MAX_AGE_MILLIS) {
            clear(request);
            return null;
        }
        return delegate.loadAuthorizationRequest(request);
    }

    @Override
    public void saveAuthorizationRequest(OAuth2AuthorizationRequest authorizationRequest,
            HttpServletRequest request, HttpServletResponse response) {
        if (authorizationRequest == null) {
            clear(request);
            return;
        }
        HttpSession session = request.getSession();
        session.setMaxInactiveInterval(300);
        session.setAttribute(CREATED_AT, System.currentTimeMillis());
        delegate.saveAuthorizationRequest(authorizationRequest, request, response);
    }

    @Override
    public OAuth2AuthorizationRequest removeAuthorizationRequest(
            HttpServletRequest request, HttpServletResponse response) {
        OAuth2AuthorizationRequest authorizationRequest = loadAuthorizationRequest(request);
        if (authorizationRequest != null) {
            delegate.removeAuthorizationRequest(request, response);
        }
        clear(request);
        return authorizationRequest;
    }

    public static void clear(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session != null) {
            session.invalidate();
        }
    }
}
