package com.smarttijara.auth;

import java.util.UUID;

/**
 * Immutable snapshot published after a seller registration is committed.
 */
public record SellerRegisteredEvent(
        UUID sellerId,
        String instanceName
) {
}
