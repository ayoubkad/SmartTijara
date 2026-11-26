package com.smarttijara.auth;

import com.smarttijara.config.GoogleOAuthProperties;
import com.smarttijara.security.TemporaryOAuth2AuthorizationRequestRepository;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class GoogleOAuthSuccessHandler implements AuthenticationSuccessHandler {
    private static final Logger log = LoggerFactory.getLogger(GoogleOAuthSuccessHandler.class);
    private final GoogleIdentityService googleIdentityService;
    private final AuthService authService;
    private final GoogleOAuthProperties properties;
    private final GoogleOAuthFailureHandler failureHandler;

    @Value("${smarttijara.security.auth-cookie-secure:true}")
    private boolean secureCookies = true;

    @Override
    public void onAuthenticationSuccess(HttpServletRequest request, HttpServletResponse response,
            Authentication authentication) throws IOException {
        String destination;
        AuthDTOs.AuthResponse auth;
        try {
            if (!(authentication instanceof OAuth2AuthenticationToken oauth)
                    || !"google".equals(oauth.getAuthorizedClientRegistrationId())
                    || !(oauth.getPrincipal() instanceof OidcUser oidc)) {
                failureHandler.redirectFailure(request, response);
                return;
            }
            // Explicit identity allowlist: no other provider attributes enter the domain.
            Seller seller = googleIdentityService.resolve(oidc.getSubject(), oidc.getEmail(),
                    Boolean.TRUE.equals(oidc.getEmailVerified()), oidc.getFullName());
            auth = authService.authenticateSeller(seller);
            destination = properties.frontend("/auth/phone".equals(auth.redirectTo())
                    ? "/auth/phone" : "/auth/google/callback");
            log.info("Authentication success provider=GOOGLE seller={}", seller.getId());
        } catch (RuntimeException exception) {
            // Never log OAuth exceptions: their messages may contain provider secrets or tokens.
            log.warn("Authentication failure provider=GOOGLE category=account_resolution_failed");
            failureHandler.redirectFailure(request, response);
            return;
        } finally {
            TemporaryOAuth2AuthorizationRequestRepository.clear(request);
            SecurityContextHolder.clearContext();
        }
        response.setHeader("Cache-Control", "no-store");
        response.addHeader(HttpHeaders.SET_COOKIE, AuthCookies.issue(auth.token(), request, secureCookies).toString());
        response.sendRedirect(destination);
    }
}
