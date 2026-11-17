package com.smarttijara.conversation;

import static com.smarttijara.conversation.ConversationStreamConstants.PUB_CHANNEL_PREFIX;
import static com.smarttijara.conversation.ConversationStreamConstants.STREAM_KEY_PREFIX;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Shared after-commit Redis Stream/PubSub publication for conversation snapshots. */
@Slf4j
final class ConversationStreamSupport {

    private static final long STREAM_MAX_LEN = 1_000L;

    private record StreamTransport(StringRedisTemplate redis, ObjectMapper objectMapper) {
        boolean ready() {
            return redis != null && objectMapper != null;
        }
    }

    private record PubSubDelivery(Conversation conversation, Map<String, String> event, RecordId recordId) {}

    private ConversationStreamSupport() {
    }

    static void runAfterCommit(Runnable action) {
        if (isSynchronizedActiveTransaction()) {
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

    private static boolean isSynchronizedActiveTransaction() {
        return TransactionSynchronizationManager.isActualTransactionActive()
                && TransactionSynchronizationManager.isSynchronizationActive();
    }

    static void publishConversationAfterCommit(
            Conversation conversation, StringRedisTemplate redis, ObjectMapper objectMapper) {
        if (conversation == null) {
            return;
        }
        runAfterCommit(() -> publishConversationNow(conversation, redis, objectMapper));
    }

    static void publishConversationNow(
            Conversation conversation, StringRedisTemplate redis, ObjectMapper objectMapper) {
        UUID sellerId = conversation.getSellerId();
        RealtimeDiagnostics.mark("conversation_committed_at", sellerId, conversation.getLastMessageId());
        evictDashboardOverviewCache(redis, sellerId);
        StreamTransport transport = new StreamTransport(redis, objectMapper);
        if (!transport.ready()) {
            return;
        }
        String streamKey = STREAM_KEY_PREFIX + sellerId;
        try {
            Map<String, String> event = buildConversationEventPayload(conversation, objectMapper);
            RecordId recordId = redis.opsForStream() != null ? redis.opsForStream().add(streamKey, event) : null;
            trimStreamSafely(redis, streamKey, conversation.getId());
            if (recordId == null) {
                log.warn("Redis Stream returned null RecordId for conversationId={} streamKey={}",
                        conversation.getId(), streamKey);
                return;
            }
            log.info("Successfully published conversationId={} (status={}, lastMessageRole={}) to inbox stream",
                    conversation.getId(), conversation.getStatus(), conversation.getLastMessageRole());
            publishConversationPubSub(transport, new PubSubDelivery(conversation, event, recordId));
        } catch (Exception exception) {
            log.error("Could not publish inbox stream event conversationId={} error={}",
                    conversation.getId(), exception.getMessage(), exception);
        }
    }

    static void evictDashboardOverviewCache(StringRedisTemplate redis, UUID sellerId) {
        if (redis == null || sellerId == null) {
            return;
        }
        try {
            redis.delete(ConversationCommands.DASHBOARD_OVERVIEW_CACHE_KEY_PREFIX + sellerId);
        } catch (Exception exception) {
            log.warn("Failed to invalidate dashboard overview cache sellerId={} error={}",
                    sellerId, exception.getMessage());
        }
    }

    static void trimStreamSafely(StringRedisTemplate redis, String streamKey, Object itemId) {
        try {
            if (redis != null && redis.opsForStream() != null) {
                redis.opsForStream().trim(streamKey, STREAM_MAX_LEN, true);
            }
        } catch (Exception exception) {
            log.warn("Could not trim inbox stream id={} streamKey={} error={}",
                    itemId, streamKey, exception.getMessage());
        }
    }

    private static Map<String, String> buildConversationEventPayload(
            Conversation conversation, ObjectMapper objectMapper) throws Exception {
        ConversationDTOs.ConversationSummary summary = ConversationDTOs.ConversationSummary.fromEntity(conversation, 0);
        String summaryJson = objectMapper.writeValueAsString(summary);
        Map<String, String> event = new HashMap<>();
        event.put("event", "conversation");
        event.put("data", summaryJson);
        event.put("type", "conversation.updated");
        event.put("payload", summaryJson);
        return event;
    }

    private static void publishConversationPubSub(StreamTransport transport, PubSubDelivery delivery) {
        Conversation conversation = delivery.conversation();
        Map<String, String> pubSubEvent = new HashMap<>(delivery.event());
        pubSubEvent.put("id", delivery.recordId().getValue());
        try {
            RealtimeDiagnostics.mark("summary_published_at", conversation.getSellerId(), conversation.getLastMessageId());
            transport.redis().convertAndSend(PUB_CHANNEL_PREFIX + conversation.getSellerId(),
                    transport.objectMapper().writeValueAsString(pubSubEvent));
        } catch (Exception exception) {
            log.warn("Could not publish inbox Pub/Sub event conversationId={} error={}",
                    conversation.getId(), exception.getMessage());
        }
    }
}
