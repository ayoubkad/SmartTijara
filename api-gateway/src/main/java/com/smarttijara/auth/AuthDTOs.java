package com.smarttijara.auth;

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

    enum WhatsAppProvisioningStatus {
        PENDING,
        PROVISIONING,
        READY,
        FAILED
    }
}
