package com.smarttijara.conversation;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;
import com.smarttijara.common.LogSanitizer;
import com.smarttijara.order.WhatsAppPurchaseService;
import org.springframework.beans.factory.annotation.Autowired;

@Slf4j
@Service
@RequiredArgsConstructor
public class ConversationHistoryService {

    private static final Duration LANE_CLOCK_TTL = Duration.ofHours(1);
    private static final int TIMESTAMP_SECONDS_WIDTH = 20;
    private static final int TIMESTAMP_NANOS_WIDTH = 9;
    private static final int TIMESTAMP_TOKEN_LENGTH = TIMESTAMP_SECONDS_WIDTH + TIMESTAMP_NANOS_WIDTH;
    
    private static final RedisScript<String> MONOTONIC_TIMESTAMP_SCRIPT = new DefaultRedisScript<>(
            """
            local requested = ARGV[1]
            local previous = redis.call('GET', KEYS[1])
            local ordered = requested
            if previous and requested <= previous then
              local seconds = tonumber(string.sub(previous, 1, 20))
              local nanos = tonumber(string.sub(previous, 21, 29))
              if nanos < 999999999 then
                nanos = nanos + 1
              else
                seconds = seconds + 1
                nanos = 0
              end
              ordered = string.format('%020d%09d', seconds, nanos)
            end
            redis.call('SET', KEYS[1], ordered, 'PX', ARGV[2])
            return ordered
            """,
            String.class
    );

    private final ConversationService conversationService;
    private final StringRedisTemplate redisTemplate;
    private java.time.Clock sourceClock = java.time.Clock.systemUTC();

    @org.springframework.beans.factory.annotation.Autowired
    public void setSourceClock(java.time.Clock sourceClock) { this.sourceClock = sourceClock; }
    private WhatsAppPurchaseService whatsAppPurchases;

    @Autowired(required = false)
    public void setWhatsAppPurchases(WhatsAppPurchaseService whatsAppPurchases) { this.whatsAppPurchases = whatsAppPurchases; }

    /** Commits metadata first, then uses the existing ordered, ID-deduplicated history lane. */
    @Transactional
    public InboundRouting recordIncomingMessage(UUID sellerId, String phone, String customerName,
            String content, String status, String messageId) {
        return recordIncomingMessage(sellerId, phone, customerName, content, status, messageId, null);
    }

    @Transactional
    public InboundRouting recordIncomingMessage(UUID sellerId, String phone, String customerName,
            String content, String status, String messageId, Instant sourceOccurredAt) {
        return recordIncomingMessage(sellerId, phone, customerName, content, status, messageId,
                sourceOccurredAt, Instant.now(sourceClock));
    }

    @Transactional
    public InboundRouting recordIncomingMessage(UUID sellerId, String phone, String customerName,
            String content, String status, String messageId, Instant sourceOccurredAt, Instant sourceReceivedAt) {
        ConversationDTOs.ConversationSummary summary = conversationService.upsert(
                sellerId, phone, customerName, content, "CUSTOMER", status, 0, false,
                messageId, null);
        // Capture the generation while the upsert's conversation lock is still held.
        long aiEpoch = conversationService.whatsAppAiEpoch(sellerId, summary.id());
        if (whatsAppPurchases != null) whatsAppPurchases.recordCustomerSource(sellerId, summary.id(), aiEpoch,
                messageId, content, sourceOccurredAt, sourceReceivedAt);
        recordMessage(sellerId, phone, "CUSTOMER", content, messageId, null, summary.id());
        return new InboundRouting(summary.id(), aiEpoch);
    }

    public record InboundRouting(UUID conversationId, long aiEpoch) {}

    public String recordMessage(
            UUID sellerId,
            String customerPhone,
            String role,
            String content,
            String messageId,
            Instant createdAt,
            @Nullable UUID conversationId
    ) {
        Instant orderedCreatedAt = nextMonotonicCreatedAt(sellerId, customerPhone, createdAt);
        return conversationService.appendHistory(
                sellerId,
                customerPhone,
                role,
                content,
                messageId,
                orderedCreatedAt,
                conversationId,
                null
        );
    }

    private Instant nextMonotonicCreatedAt(UUID sellerId, String normalizedPhone, Instant requestedCreatedAt) {
        Instant candidate = requestedCreatedAt != null ? requestedCreatedAt : Instant.now();
        String laneKey = laneTimestampKey(sellerId, normalizedPhone);
        try {
            String orderedToken = redisTemplate.execute(
                    MONOTONIC_TIMESTAMP_SCRIPT,
                    List.of(laneKey),
                    timestampToken(candidate),
                    Long.toString(LANE_CLOCK_TTL.toMillis())
            );
            if (!StringUtils.hasText(orderedToken)) {
                throw new IllegalStateException("Redis monotonic timestamp script returned no token.");
            }
            return parseTimestampToken(orderedToken);
        } catch (ResponseStatusException exception) {
            throw exception;
        } catch (Exception exception) {
            log.warn("Could not reserve monotonic chat timestamp sellerId={} phone={} error={}",
                    sellerId, LogSanitizer.sanitize(normalizedPhone), LogSanitizer.sanitize(exception.getMessage()));
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "Could not serialize message timeline."
            );
        }
    }

    private static String laneTimestampKey(UUID sellerId, String normalizedPhone) {
        return "smarttijara:conversation:lane:ts:" + sellerId + ":" + normalizedPhone;
    }

    private static String timestampToken(Instant instant) {
        if (instant.getEpochSecond() < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "createdAt must be at or after 1970-01-01T00:00:00Z.");
        }
        return String.format(
                Locale.ROOT,
                "%0" + TIMESTAMP_SECONDS_WIDTH + "d%0" + TIMESTAMP_NANOS_WIDTH + "d",
                instant.getEpochSecond(),
                instant.getNano()
        );
    }

    private static Instant parseTimestampToken(String token) {
        if (token.length() != TIMESTAMP_TOKEN_LENGTH) {
            throw new IllegalStateException("Invalid monotonic timestamp token.");
        }
        long epochSecond = Long.parseLong(token.substring(0, TIMESTAMP_SECONDS_WIDTH));
        int nano = Integer.parseInt(token.substring(TIMESTAMP_SECONDS_WIDTH));
        return Instant.ofEpochSecond(epochSecond, nano);
    }
}
