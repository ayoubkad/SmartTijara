package com.smarttijara.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.smarttijara.config.GoogleOAuthProperties;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.oauth2.core.user.DefaultOAuth2User;

class GoogleOAuthHandlersTest {
    private GoogleIdentityService identities;
    private AuthService authService;
    private GoogleOAuthSuccessHandler success;
    private GoogleOAuthFailureHandler failure;
    private Seller seller;

    @BeforeEach
    void setUp() {
        identities = mock(GoogleIdentityService.class);
        authService = mock(AuthService.class);
        GoogleOAuthProperties properties = new GoogleOAuthProperties("test-id", "test-secret",
                URI.create("http://localhost:3000"));
        failure = new GoogleOAuthFailureHandler(properties);
        success = new GoogleOAuthSuccessHandler(identities, authService, properties, failure);
        seller = new Seller();
        seller.setId(UUID.randomUUID());
        seller.setPersonalPhone("+212612345678");
    }

    @AfterEach
    void clearContext() { SecurityContextHolder.clearContext(); }

    @Test
    void validGoogleOidcIssuesExistingSmarttijaraJwtCookieWithoutConsumingPhoneClaims() throws Exception {
        var request = new MockHttpServletRequest();
        request.setSecure(true);
        var session = (MockHttpSession) request.getSession();
        var response = new MockHttpServletResponse();
        var oidc = googleOidc();
        SecurityContextHolder.getContext().setAuthentication(oidc);
        when(identities.resolve("google-stable-subject", "seller@example.com", true, "Seller Name"))
                .thenReturn(seller);
        when(authService.authenticateSeller(seller)).thenReturn(authResponse("/dashboard"));

        success.onAuthenticationSuccess(request, response, oidc);

        verify(identities).resolve("google-stable-subject", "seller@example.com", true, "Seller Name");
        verify(authService).authenticateSeller(seller);
        assertThat(seller.getPersonalPhone()).isEqualTo("+212612345678");
        assertThat(response.getRedirectedUrl()).isEqualTo("http://localhost:3000/auth/google/callback");
        assertThat(response.getRedirectedUrl()).doesNotContain("smarttijara-jwt", "google-id-token", "code=", "token=");
        assertThat(response.getHeader("Set-Cookie")).contains("jwt=smarttijara-jwt", "HttpOnly", "Secure", "SameSite=Lax", "Path=/");
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(session.isInvalid()).isTrue();
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    void googleUserRequiringPhoneRedirectsToPhoneWithoutPuttingJwtInUrl() throws Exception {
        var request = new MockHttpServletRequest();
        var response = new MockHttpServletResponse();
        when(identities.resolve(any(), any(), anyBoolean(), any())).thenReturn(seller);
        when(authService.authenticateSeller(seller)).thenReturn(authResponse("/auth/phone"));

        success.onAuthenticationSuccess(request, response, googleOidc());

        assertThat(response.getRedirectedUrl()).isEqualTo("http://localhost:3000/auth/phone");
        assertThat(response.getHeader("Set-Cookie")).contains("jwt=smarttijara-jwt");
        assertThat(response.getRedirectedUrl()).doesNotContain("token", "code", "jwt");
    }

    @Test
    void accountResolutionFailureReturnsGenericCodeAndNoSmarttijaraCookie() throws Exception {
        var request = new MockHttpServletRequest();
        var session = (MockHttpSession) request.getSession();
        var response = new MockHttpServletResponse();
        when(identities.resolve(any(), any(), anyBoolean(), any())).thenThrow(
                new IllegalStateException("private database failure token=secret-and-phone=+212600000000"));

        success.onAuthenticationSuccess(request, response, googleOidc());

        assertThat(response.getRedirectedUrl()).isEqualTo("http://localhost:3000/auth/login?error=google_auth_failed");
        assertThat(response.getHeader("Set-Cookie")).isNull();
        assertThat(session.isInvalid()).isTrue();
        verifyNoInteractions(authService);
    }

    @Test
    void nonOidcOrNonGoogleAuthenticationCannotCreateAnAccount() throws Exception {
        var authorities = List.of(new SimpleGrantedAuthority("ROLE_USER"));
        var oauthUser = new DefaultOAuth2User(authorities, Map.of("sub", "some-subject"), "sub");
        for (var authentication : List.of(
                new OAuth2AuthenticationToken(oauthUser, authorities, "google"),
                new OAuth2AuthenticationToken(googleOidc().getPrincipal(), authorities, "other-provider"),
                UsernamePasswordAuthenticationToken.authenticated("password-user", null, authorities))) {
            var request = new MockHttpServletRequest();
            var response = new MockHttpServletResponse();
            success.onAuthenticationSuccess(request, response, authentication);
            assertThat(response.getRedirectedUrl()).isEqualTo("http://localhost:3000/auth/login?error=google_auth_failed");
            assertThat(response.getHeader("Set-Cookie")).isNull();
        }
        verifyNoInteractions(identities, authService);
    }

    @Test
    void providerFailureNeverExposesOAuthExceptionAndClearsTemporarySecurityState() throws Exception {
        var request = new MockHttpServletRequest();
        var session = (MockHttpSession) request.getSession();
        var response = new MockHttpServletResponse();
        SecurityContextHolder.getContext().setAuthentication(googleOidc());

        failure.onAuthenticationFailure(request, response,
                new OAuth2AuthenticationException("access_denied: authorization_code=private-code token=private-token"));

        assertThat(response.getRedirectedUrl()).isEqualTo("http://localhost:3000/auth/login?error=google_auth_failed");
        assertThat(response.getContentAsString()).doesNotContain("private-code", "private-token");
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(session.isInvalid()).isTrue();
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    private AuthDTOs.AuthResponse authResponse(String redirect) {
        return new AuthDTOs.AuthResponse("smarttijara-jwt", seller.getId(), "Seller Name",
                AuthDTOs.WhatsAppProvisioningStatus.READY, redirect);
    }

    private static OAuth2AuthenticationToken googleOidc() {
        var claims = Map.<String, Object>of("sub", "google-stable-subject", "email", "seller@example.com",
                "email_verified", true, "name", "Seller Name", "phone_number", "+19998887777",
                "phone_number_verified", true);
        var token = new OidcIdToken("google-id-token", Instant.now(), Instant.now().plusSeconds(300), claims);
        var user = new DefaultOidcUser(List.of(new SimpleGrantedAuthority("ROLE_USER")), token);
        return new OAuth2AuthenticationToken(user, user.getAuthorities(), "google");
    }
}
