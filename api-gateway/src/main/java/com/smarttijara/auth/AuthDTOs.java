package com.smarttijara.auth;

import com.smarttijara.security.SellerPlanResolver.SellerPlan;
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
            String token,
            UUID sellerId,
            String name
    ) {
    }

    record RegisterResponse(
            String token,
            UUID sellerId,
            String name,
            String qrCodeBase64,
            WhatsAppProvisioningStatus whatsappProvisioningStatus,
            String registrationMessage
    ) {
    }

    record WhatsAppOnboardingResponse(
            WhatsAppProvisioningStatus status,
            String qrCodeBase64,
            String detail
    ) {
    }

    record ProfileResponse(
            UUID id,
            String name,
            String email,
            String personalPhone,
            SellerPlan plan
    ) {
        public static ProfileResponse fromEntity(Seller seller) {
            return new ProfileResponse(
                    seller.getId(),
                    seller.getName(),
                    seller.getEmail(),
                    seller.getPersonalPhone(),
                    seller.getPlan()
            );
        }
    }

    record UpdateProfileRequest(
            @NotBlank String name,
            String personalPhone,
            String currentPassword
    ) {
    }

    enum WhatsAppProvisioningStatus {
        PENDING,
        PROVISIONING,
        /** Baileys session is open and handling messages. */
        READY,
        /** QR is available and waiting for a phone scan. */
        AWAITING_SCAN,
        DISCONNECTED,
        FAILED
    }
}
