package com.smarttijara.auth;

import com.smarttijara.security.AuthenticatedSeller;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/whatsapp")
@RequiredArgsConstructor
public class WhatsAppOnboardingController {

    private final AuthService authService;

    @GetMapping("/onboarding/{sellerId}")
    public AuthDTOs.WhatsAppOnboardingResponse getWhatsAppOnboarding(
            @PathVariable UUID sellerId,
            @AuthenticationPrincipal AuthenticatedSeller authenticatedSeller
    ) {
        return authService.getWhatsAppOnboarding(requireMatchingSellerId(sellerId, authenticatedSeller));
    }

    @PostMapping("/onboarding/{sellerId}/retry")
    public AuthDTOs.WhatsAppOnboardingResponse retryWhatsAppOnboarding(
            @PathVariable UUID sellerId,
            @AuthenticationPrincipal AuthenticatedSeller authenticatedSeller
    ) {
        return authService.retryWhatsAppProvisioning(requireMatchingSellerId(sellerId, authenticatedSeller));
    }

    private static UUID requireMatchingSellerId(UUID pathSellerId, AuthenticatedSeller authenticatedSeller) {
        if (authenticatedSeller == null || authenticatedSeller.sellerId() == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authenticated seller is required.");
        }
        if (!authenticatedSeller.sellerId().equals(pathSellerId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Seller mismatch.");
        }
        return pathSellerId;
    }
}
