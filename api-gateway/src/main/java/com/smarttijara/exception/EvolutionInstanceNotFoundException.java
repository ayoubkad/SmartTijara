package com.smarttijara.exception;

import java.util.UUID;

public class EvolutionInstanceNotFoundException extends RuntimeException {

    private final UUID sellerId;

    public EvolutionInstanceNotFoundException(UUID sellerId) {
        super("Evolution WhatsApp instance is not configured for sellerId=" + sellerId);
        this.sellerId = sellerId;
    }

    public UUID sellerId() {
        return sellerId;
    }
}
