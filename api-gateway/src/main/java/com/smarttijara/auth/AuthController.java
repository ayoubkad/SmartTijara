package com.smarttijara.auth;

import com.smarttijara.security.AuthenticatedSeller;
import jakarta.validation.Valid;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;
    private final SellerService sellerService;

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
        return new PromptResponse(sellerService.getCustomPrompt(requireSellerId(authenticatedSeller)));
    }

    @PutMapping("/prompt")
    public ResponseEntity<Void> updatePrompt(
            @AuthenticationPrincipal AuthenticatedSeller authenticatedSeller,
            @Valid @RequestBody UpdatePromptRequest request
    ) {
        sellerService.updateCustomPrompt(requireSellerId(authenticatedSeller), request.customPrompt());
        return ResponseEntity.ok().build();
    }

    @PostMapping("/register")
    public ResponseEntity<AuthDTOs.RegisterResponse> register(@Valid @RequestBody AuthDTOs.RegisterRequest request) {
        AuthDTOs.RegisterResponse response = authService.register(request);
        ResponseCookie cookie = ResponseCookie.from("jwt", response.token())
                .httpOnly(true)
                .path("/")
                .maxAge(12 * 60 * 60)
                .sameSite("Lax")
                .build();
        
        return ResponseEntity.status(HttpStatus.CREATED)
                .header(HttpHeaders.SET_COOKIE, cookie.toString())
                .body(response);
    }

    @PostMapping("/login")
    public ResponseEntity<AuthDTOs.AuthResponse> login(@Valid @RequestBody AuthDTOs.LoginRequest request) {
        AuthDTOs.AuthResponse response = authService.login(request);
        ResponseCookie cookie = ResponseCookie.from("jwt", response.token())
                .httpOnly(true)
                .path("/")
                .maxAge(12 * 60 * 60)
                .sameSite("Lax")
                .build();

        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, cookie.toString())
                .body(response);
    }

    @GetMapping("/whatsapp/onboarding")
    public AuthDTOs.WhatsAppOnboardingResponse getWhatsAppOnboarding(
            @AuthenticationPrincipal AuthenticatedSeller authenticatedSeller
    ) {
        return authService.getWhatsAppOnboarding(requireSellerId(authenticatedSeller));
    }

    @PostMapping("/whatsapp/onboarding/retry")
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
