package com.smarttijara.auth;

import com.smarttijara.config.GoogleOAuthProperties;
import com.smarttijara.security.TemporaryOAuth2AuthorizationRequestRepository;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class GoogleOAuthFailureHandler implements AuthenticationFailureHandler {
    private final GoogleOAuthProperties properties;

    @Override
    public void onAuthenticationFailure(HttpServletRequest request, HttpServletResponse response,
            AuthenticationException exception) throws IOException {
        redirectFailure(request, response);
    }

    public void redirectFailure(HttpServletRequest request, HttpServletResponse response) throws IOException {
        TemporaryOAuth2AuthorizationRequestRepository.clear(request);
        SecurityContextHolder.clearContext();
        response.setHeader("Cache-Control", "no-store");
        response.sendRedirect(properties.frontend("/auth/login?error=google_auth_failed"));
    }
}
