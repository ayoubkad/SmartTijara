package com.smarttijara.auth;

import java.util.Locale;
import java.util.UUID;

record OnboardingStateCommand(
        UUID id,
        String name,
        String email,
        String rawPassword,
        String personalPhone,
        String whatsappInstanceName
) {
    String normalizedEmail() {
        return email.trim().toLowerCase(Locale.ROOT);
    }

    NewSellerSpec toNewSellerSpec(String resolvedEmail) {
        return new NewSellerSpec(id, name, resolvedEmail, whatsappInstanceName);
    }
}
