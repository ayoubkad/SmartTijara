package com.smarttijara.auth;

import java.util.UUID;

/**
 * Minimal immutable view used by the WhatsApp health-check worker.
 *
 * <p>Keeping this projection separate from {@link Seller} prevents a large
 * scheduled scan from retaining managed JPA entities or accidentally loading
 * sensitive seller data such as password hashes.</p>
 */
public record WhatsAppConnectionTarget(UUID sellerId, String instanceName) {
}
