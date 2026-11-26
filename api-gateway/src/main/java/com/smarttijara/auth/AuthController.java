package com.smarttijara.auth;

import com.smarttijara.security.AuthenticatedSeller;
import jakarta.validation.Valid;
import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;
    private final SellerService sellerService;

    @Value("${smarttijara.security.auth-cookie-secure:true}")
    private boolean secureCookies = true;

    @GetMapping("/session")
    public ResponseEntity<AuthDTOs.AuthResponse> getSession(
            @AuthenticationPrincipal AuthenticatedSeller authenticatedSeller,
            HttpServletRequest request
    ) {
        Object token = request.getAttribute(com.smarttijara.security.JwtAuthFilter.AUTHENTICATED_TOKEN_ATTRIBUTE);
        if (!(token instanceof String currentToken) || currentToken.isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authenticated seller is required.");
        }
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(authService.getSession(requireSellerId(authenticatedSeller), currentToken));
    }

    @PostMapping("/profile/phone")
    public AuthDTOs.ProfileResponse completePhone(
            @AuthenticationPrincipal AuthenticatedSeller authenticatedSeller,
            @Valid @RequestBody AuthDTOs.CompletePhoneRequest request
    ) {
        return authService.completePersonalPhone(requireSellerId(authenticatedSeller), request.personalPhone());
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(HttpServletRequest request) {
        String tokenToRevoke = null;
        Object attrToken = request.getAttribute(com.smarttijara.security.JwtAuthFilter.AUTHENTICATED_TOKEN_ATTRIBUTE);
        if (attrToken instanceof String currentToken && !currentToken.isBlank()) {
            tokenToRevoke = currentToken;
        } else {
            String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
            if (authHeader != null && authHeader.regionMatches(true, 0, "Bearer ", 0, 7)) {
                tokenToRevoke = authHeader.substring(7).trim();
            } else if (request.getCookies() != null) {
                for (jakarta.servlet.http.Cookie cookie : request.getCookies()) {
                    if (AuthCookies.JWT_COOKIE.equals(cookie.getName()) && cookie.getValue() != null && !cookie.getValue().isBlank()) {
                        tokenToRevoke = cookie.getValue();
                        break;
                    }
                }
            }
        }
        if (tokenToRevoke != null && !tokenToRevoke.isBlank()) {
            authService.revokeSessionToken(tokenToRevoke);
        }
        com.smarttijara.security.TemporaryOAuth2AuthorizationRequestRepository.clear(request);
        org.springframework.security.core.context.SecurityContextHolder.clearContext();
        return ResponseEntity.noContent().header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header(HttpHeaders.SET_COOKIE, AuthCookies.clear(request, secureCookies).toString()).build();
    }

    @GetMapping("/profile")
    public AuthDTOs.ProfileResponse getProfile(
            @AuthenticationPrincipal AuthenticatedSeller authenticatedSeller
    ) {
        return authService.getProfile(requireSellerId(authenticatedSeller));
    }

    @PutMapping("/profile")
    public AuthDTOs.ProfileResponse updateProfile(
            @AuthenticationPrincipal AuthenticatedSeller authenticatedSeller,
            @Valid @RequestBody AuthDTOs.UpdateProfileRequest request
    ) {
        return authService.updateProfile(requireSellerId(authenticatedSeller), request);
    }

    @PatchMapping("/channel-ai/{channel}")
    public AuthDTOs.ProfileResponse toggleChannelAi(
            @AuthenticationPrincipal AuthenticatedSeller authenticatedSeller,
            @PathVariable String channel,
            @RequestParam(required = false) Boolean enabled,
            @RequestBody(required = false) AuthDTOs.ChannelAiToggleRequest request
    ) {
        Boolean resolvedEnabled = enabled != null ? enabled : (request != null ? request.enabled() : null);
        if (resolvedEnabled == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Missing 'enabled' parameter");
        }
        return authService.toggleChannelAi(requireSellerId(authenticatedSeller), channel, resolvedEnabled);
    }

    @PostMapping("/onboarding/dismiss")
    public ResponseEntity<Void> dismissOnboarding(
            @AuthenticationPrincipal AuthenticatedSeller authenticatedSeller
    ) {
        authService.dismissOnboarding(requireSellerId(authenticatedSeller));
        return ResponseEntity.ok().build();
    }

    @GetMapping("/prompt")
    public PromptResponse getPrompt(
            @AuthenticationPrincipal AuthenticatedSeller authenticatedSeller
    ) {
        return sellerService.getPromptConfig(requireSellerId(authenticatedSeller));
    }

    @PutMapping("/prompt")
    public ResponseEntity<Void> updatePrompt(
            @AuthenticationPrincipal AuthenticatedSeller authenticatedSeller,
            @Valid @RequestBody UpdatePromptRequest request
    ) {
        sellerService.updatePromptConfig(requireSellerId(authenticatedSeller), request);
        return ResponseEntity.ok().build();
    }

    @PostMapping("/register")
    public ResponseEntity<AuthDTOs.RegisterResponse> register(@Valid @RequestBody AuthDTOs.RegisterRequest request,
            HttpServletRequest servletRequest) {
        AuthDTOs.RegisterResponse response = authService.register(request);
        
        return ResponseEntity.status(HttpStatus.CREATED)
                .header(HttpHeaders.SET_COOKIE, AuthCookies.issue(response.token(), servletRequest, secureCookies).toString())
                .body(response);
    }

    @PostMapping("/login")
    public ResponseEntity<AuthDTOs.AuthResponse> login(@Valid @RequestBody AuthDTOs.LoginRequest request,
            HttpServletRequest servletRequest) {
        AuthDTOs.AuthResponse response = authService.login(request);

        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, AuthCookies.issue(response.token(), servletRequest, secureCookies).toString())
                .body(response);
    }

    @GetMapping("/whatsapp/onboarding")
    public AuthDTOs.WhatsAppOnboardingResponse getWhatsAppOnboarding(
            @AuthenticationPrincipal AuthenticatedSeller authenticatedSeller
    ) {
        return authService.getWhatsAppOnboarding(requireSellerId(authenticatedSeller));
    }

    @PostMapping("/whatsapp/disconnect")
    public AuthDTOs.WhatsAppConnectionResponse disconnectWhatsApp(
            @AuthenticationPrincipal AuthenticatedSeller authenticatedSeller
    ) {
        return authService.disconnectWhatsApp(requireSellerId(authenticatedSeller));
    }

    @PostMapping({"/whatsapp/onboarding/retry", "/whatsapp/reconnect"})
    public AuthDTOs.WhatsAppOnboardingResponse retryWhatsAppOnboarding(
            @AuthenticationPrincipal AuthenticatedSeller authenticatedSeller
    ) {
        return authService.retryWhatsAppProvisioning(requireSellerId(authenticatedSeller));
    }

    private static UUID requireSellerId(AuthenticatedSeller authenticatedSeller) {
        if (authenticatedSeller == null || authenticatedSeller.sellerId() == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authenticated seller is required.");
        }
        return authenticatedSeller.sellerId();
    }
}
