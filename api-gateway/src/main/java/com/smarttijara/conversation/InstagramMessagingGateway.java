package com.smarttijara.conversation;

import java.time.Instant;
import java.util.UUID;

/** Minimal outbound boundary; provider credentials and protocol remain in the adapter. */
public interface InstagramMessagingGateway {
    String sendText(UUID sellerId, UUID integrationId, String recipientId, String text,
            Instant lastCustomerMessageAt);
    String sendImage(UUID sellerId, UUID integrationId, String recipientId, String imageUrl,
            Instant lastCustomerMessageAt);
}
