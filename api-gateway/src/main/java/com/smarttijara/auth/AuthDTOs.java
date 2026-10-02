package com.smarttijara.auth;

import com.smarttijara.security.SellerPlanResolver.SellerPlan;
import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.UUID;

public interface AuthDTOs {

    record RegisterRequest(
            @NotBlank @Email String email,
            @NotBlank String name,
            @NotBlank @Size(min = 8) String password,
            String personalPhone
    ) {
    }

    record LoginRequest(
            @NotBlank String email,
            @NotBlank String password
    ) {
    }

    record AuthResponse(
            @JsonIgnore String token,
            UUID sellerId,
            String name,
            WhatsAppProvisioningStatus whatsappProvisioningStatus,
            String redirectTo
    ) {
        public static AuthResponse afterLogin(
                String token,
                Seller seller,
                String redirectTo
        ) {
            return new AuthResponse(
                    token,
                    seller.getId(),
                    seller.getName(),
                    seller.getWhatsAppStatus(),
                    redirectTo
            );
        }
    }

    record RegisterResponse(
            @JsonIgnore String token,
            UUID sellerId,
            String name,
            String qrCodeBase64,
            WhatsAppProvisioningStatus whatsappProvisioningStatus,
            String registrationMessage
    ) {
    }

    record WhatsAppOnboardingResponse(
            WhatsAppOnboardingStatus status,
            String qrCodeBase64,
            String errorMessage
    ) {
    }

    /**
     * Public onboarding contract.  This intentionally does not expose the more
     * granular persistence states used by the gateway internally.
     */
    enum WhatsAppOnboardingStatus {
        INITIALIZING,
        QR_READY,
        CONNECTED,
        EXPIRED,
        FAILED
    }

    record ProfileResponse(
            UUID id,
            String name,
            String email,
            String personalPhone,
            SellerPlan plan,
            WhatsAppProvisioningStatus whatsappStatus,
            boolean onboardingDismissed,
            boolean phoneCompletionRequired
    ) {
        public ProfileResponse(UUID id, String name, String email, String personalPhone,
                SellerPlan plan, WhatsAppProvisioningStatus whatsappStatus, boolean onboardingDismissed) {
            this(id, name, email, personalPhone, plan, whatsappStatus, onboardingDismissed, false);
        }

        public static ProfileResponse fromEntity(Seller seller) {
            return new ProfileResponse(
                    seller.getId(),
                    seller.getName(),
                    seller.getEmail(),
                    seller.getPersonalPhone(),
                    seller.getPlan(),
                    seller.getWhatsAppStatus(),
                    seller.getOnboardingDismissedAt() != null,
                    seller.isPhoneCompletionRequired()
            );
        }
    }

    record UpdateProfileRequest(
            @NotBlank String name,
            String personalPhone,
            String currentPassword
    ) {
    }

    record CompletePhoneRequest(@NotBlank String personalPhone) {
    }

    enum WhatsAppProvisioningStatus {
        PENDING_ONBOARDING,
        PENDING,
        PROVISIONING,
        /** Baileys session is open and handling messages. */
        READY,
        /** QR is available and waiting for a phone scan. */
        AWAITING_SCAN,
        /** The QR was not scanned before its onboarding deadline. */
        EXPIRED,
        DISCONNECTED,
        FAILED
    }
}
