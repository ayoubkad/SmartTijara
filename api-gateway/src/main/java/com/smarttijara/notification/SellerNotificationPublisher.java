package com.smarttijara.notification;

import static com.smarttijara.conversation.ConversationStreamConstants.PUB_CHANNEL_PREFIX;
import static com.smarttijara.conversation.ConversationStreamConstants.STREAM_KEY_PREFIX;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.notification.SellerNotificationDTOs.NotificationSummary;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Publishes seller notification events to the seller's SSE stream strictly after transaction commit. */
@Slf4j
@Component
@RequiredArgsConstructor
public class SellerNotificationPublisher {

    private static final long STREAM_MAX_LEN = 1_000L;

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    void publishCreatedAfterCommit(UUID sellerId, NotificationSummary summary) {
        runAfterCommit(() -> publishToStreamAndPubSub(sellerId, "notification.created", summary));
    }

    void publishStateSyncAfterCommit(UUID sellerId, String eventName, Object payload) {
        runAfterCommit(() -> publishPubSubOnly(sellerId, eventName, payload));
    }

    private void runAfterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isActualTransactionActive()
                && TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
            return;
        }
        action.run();
    }

    private void publishToStreamAndPubSub(UUID sellerId, String eventName, NotificationSummary summary) {
        if (!canPublish(sellerId)) {
            return;
        }
        try {
            Map<String, String> event = buildEvent(eventName, summary);
            String streamKey = STREAM_KEY_PREFIX + sellerId;
            RecordId recordId = redisTemplate.opsForStream() != null
                    ? redisTemplate.opsForStream().add(streamKey, event)
                    : null;
            trimStreamSafely(streamKey);
            publishPubSubMap(sellerId, event, recordId);
        } catch (Exception exception) {
            log.warn("Could not publish seller notification SSE sellerId={} event={} error={}",
                    sellerId, eventName, exception.getMessage());
        }
    }

    private void publishPubSubOnly(UUID sellerId, String eventName, Object payload) {
        if (!canPublish(sellerId)) {
            return;
        }
        try {
            Map<String, String> event = buildEvent(eventName, payload);
            publishPubSubMap(sellerId, event, null);
        } catch (Exception exception) {
            log.warn("Could not publish seller notification sync sellerId={} event={} error={}",
                    sellerId, eventName, exception.getMessage());
        }
    }

    private Map<String, String> buildEvent(String eventName, Object payload) throws Exception {
        String json = objectMapper.writeValueAsString(payload);
        Map<String, String> event = new HashMap<>();
        event.put("event", eventName);
        event.put("type", eventName);
        event.put("data", json);
        event.put("payload", json);
        return event;
    }

    private void publishPubSubMap(UUID sellerId, Map<String, String> event, RecordId recordId) {
        try {
            Map<String, String> pubSubEvent = new HashMap<>(event);
            if (recordId != null) {
                pubSubEvent.put("id", recordId.getValue());
            }
            redisTemplate.convertAndSend(PUB_CHANNEL_PREFIX + sellerId, objectMapper.writeValueAsString(pubSubEvent));
        } catch (Exception exception) {
            log.warn("Could not publish seller notification PubSub sellerId={} error={}",
                    sellerId, exception.getMessage());
        }
    }

    private void trimStreamSafely(String streamKey) {
        try {
            if (redisTemplate.opsForStream() != null) {
                redisTemplate.opsForStream().trim(streamKey, STREAM_MAX_LEN, true);
            }
        } catch (Exception exception) {
            log.warn("Could not trim streamKey={} error={}", streamKey, exception.getMessage());
        }
    }

    private boolean canPublish(UUID sellerId) {
        return sellerId != null && redisTemplate != null && objectMapper != null;
    }
}
