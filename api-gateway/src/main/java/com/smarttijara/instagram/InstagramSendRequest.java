package com.smarttijara.instagram;

import java.time.Instant;
import java.util.UUID;

record InstagramSendRequest(
        UUID sellerId,
        UUID integrationId,
        String recipientId,
        String payload,
        Instant lastCustomerMessageAt
) {}
