package com.smarttijara.conversation;

import java.util.UUID;

/**
 * Raised when a mutation targets a seller that no longer exists (e.g. abandoned onboarding cleanup).
 * Internal API controllers map this to a non-retryable 2xx response for the AI service.
 */
public class SellerDeletedException extends RuntimeException {

    private final UUID sellerId;

    public SellerDeletedException(UUID sellerId) {
        super("Seller " + sellerId + " not found. Cannot create conversation for deleted seller.");
        this.sellerId = sellerId;
    }

    public UUID getSellerId() {
        return sellerId;
    }
}
