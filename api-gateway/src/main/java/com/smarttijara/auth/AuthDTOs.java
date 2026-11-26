package com.smarttijara.auth;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.smarttijara.security.SellerPlanResolver.SellerPlan;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import java.time.Instant;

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

    /**
     * {@code token} exists only so the controller can set the HttpOnly {@code jwt} cookie.
     * Jackson must not write it: the browser authenticates with that cookie, and
     * {@code sessionMarker} is the non-reversible value the widget may store.
     */
    record AuthResponse(
            @JsonIgnore String token,
            UUID sellerId,
            String name,
            WhatsAppProvisioningStatus whatsappProvisioningStatus,
            String redirectTo
    ) {
        @JsonProperty(value = "sessionMarker", access = JsonProperty.Access.READ_ONLY)
        public String sessionMarker() {
            return OpaqueSessionMarker.fromCredential(token);
        }

        @Override
        public String toString() {
            return "AuthResponse[sellerId=%s, name=%s, whatsappProvisioningStatus=%s, redirectTo=%s, sessionMarker=%s]"
                    .formatted(sellerId, name, whatsappProvisioningStatus, redirectTo, sessionMarker());
        }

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

    /**
     * {@code token} is issued only through the HttpOnly {@code jwt} cookie.
     * {@code sessionMarker} replaces it in JSON so registration cannot leak a bearer credential.
     */
    record RegisterResponse(
            @JsonIgnore String token,
            UUID sellerId,
            String name,
            String qrCodeBase64,
            WhatsAppProvisioningStatus whatsappProvisioningStatus,
            String registrationMessage
    ) {
        @JsonProperty(value = "sessionMarker", access = JsonProperty.Access.READ_ONLY)
        public String sessionMarker() {
            return OpaqueSessionMarker.fromCredential(token);
        }

        @Override
        public String toString() {
            return "RegisterResponse[sellerId=%s, name=%s, whatsappProvisioningStatus=%s, sessionMarker=%s]"
                    .formatted(sellerId, name, whatsappProvisioningStatus, sessionMarker());
        }
    }

    record WhatsAppOnboardingResponse(
            WhatsAppOnboardingStatus status,
            String qrCodeBase64,
            String errorMessage
    ) {
    }

    record WhatsAppConnectionResponse(
            WhatsAppProvisioningStatus whatsappStatus,
            Instant lastConnectedAt,
            boolean providerDisconnected,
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
            boolean phoneCompletionRequired,
            Instant lastConnectedAt,
            boolean whatsappAiEnabled,
            boolean instagramAiEnabled
    ) {
        public ProfileResponse(UUID id, String name, String email, String personalPhone,
                SellerPlan plan, WhatsAppProvisioningStatus whatsappStatus, boolean onboardingDismissed,
                boolean phoneCompletionRequired, Instant lastConnectedAt) {
            this(id, name, email, personalPhone, plan, whatsappStatus, onboardingDismissed,
                    phoneCompletionRequired, lastConnectedAt, true, true);
        }

        public ProfileResponse(UUID id, String name, String email, String personalPhone,
                SellerPlan plan, WhatsAppProvisioningStatus whatsappStatus, boolean onboardingDismissed,
                boolean phoneCompletionRequired) {
            this(id, name, email, personalPhone, plan, whatsappStatus, onboardingDismissed,
                    phoneCompletionRequired, null, true, true);
        }

        public ProfileResponse(UUID id, String name, String email, String personalPhone,
                SellerPlan plan, WhatsAppProvisioningStatus whatsappStatus, boolean onboardingDismissed) {
            this(id, name, email, personalPhone, plan, whatsappStatus, onboardingDismissed, false, null, true, true);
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
                    seller.isPhoneCompletionRequired(),
                    seller.getWhatsAppSetupAt(),
                    seller.isWhatsappAiEnabled(),
                    seller.isInstagramAiEnabled()
            );
        }
    }

    record ChannelAiToggleRequest(Boolean enabled) {}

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
        /** Unrequested provider/session loss. */
        DISCONNECTED,
        /** Merchant intention; only an explicit reconnect may clear this state. */
        DISCONNECTED_MANUAL,
        FAILED
    }
}
