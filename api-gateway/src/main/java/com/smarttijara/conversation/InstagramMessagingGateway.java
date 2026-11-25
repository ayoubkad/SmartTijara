package com.smarttijara.conversation;

import java.time.Instant;
import java.util.UUID;

/** Minimal outbound boundary; provider credentials and protocol remain in the adapter. */
public interface InstagramMessagingGateway {
    record VideoSendCommand(
            UUID sellerId,
            UUID integrationId,
            String recipientId,
            String videoUrl,
            Instant lastCustomerMessageAt) {}

    String sendText(UUID sellerId, UUID integrationId, String recipientId, String text,
            Instant lastCustomerMessageAt);
    String sendImage(UUID sellerId, UUID integrationId, String recipientId, String imageUrl,
            Instant lastCustomerMessageAt);
    String sendVideo(VideoSendCommand command);
}
