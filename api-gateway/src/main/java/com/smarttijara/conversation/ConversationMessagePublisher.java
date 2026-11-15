package com.smarttijara.conversation;

import static com.smarttijara.conversation.ConversationStreamConstants.PUB_CHANNEL_PREFIX;
import static com.smarttijara.conversation.ConversationStreamConstants.STREAM_KEY_PREFIX;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.conversation.ConversationCommands.MessagePublishCommand;
import com.smarttijara.conversation.ConversationCommands.ProviderAiUpdateCommand;
import com.smarttijara.instagram.InstagramSourceMetadata;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Publishes conversation and message updates to Redis Streams/PubSub strictly after transaction commit. */
@RequiredArgsConstructor
@Slf4j
class ConversationMessagePublisher {
    private final ConversationPersistenceGateway persistence;
    private final ObjectMapper objectMapper;

    void publish(Conversation conversation) {
        runAfterCommit(() -> doPublish(conversation));
    }

    void publishAfterCommit(Runnable action) {
        runAfterCommit(action);
    }

    void publishMessage(MessagePublishCommand cmd) {
        if (cmd.conversationId() == null && cmd.metadata().legacy()) {
            runAfterCommit(() -> doPublishMessage(cmd));
            return;
        }
        runAfterCommit(() -> doPublishMessageForConversation(cmd));
    }

    void publishProviderAiUpdate(ProviderAiUpdateCommand cmd) {
        Conversation conversation = cmd.conversation();
        if ("SENT".equals(cmd.deliveryStatus())) {
            conversation.setLastMessage(cmd.content());
            conversation.setLastMessageRole("AI");
            conversation.setLastMessageId(cmd.mid());
            conversation.setLastActivity(Instant.now());
        }
        Conversation saved = persistence.conversations().save(conversation);
        publishMessage(new MessagePublishCommand(
                saved.getSellerId(), null, saved.getId(), cmd.mid(), "AI", cmd.content(),
                cmd.occurredAt(), cmd.requestId(), cmd.deliveryStatus(), cmd.metadata(), null));
        publish(saved);
    }

    void publishProviderConversationUpdate(Conversation conversation) {
        publish(persistence.conversations().save(conversation));
    }

    void publishProviderMediaUpdate(UUID sellerId, UUID conversationId, String providerMessageId) {
        if (persistence.adapters().media == null) {
            return;
        }
        persistence.adapters().providerMessages
                .findBySellerIdAndConversationIdAndProviderMessageId(sellerId, conversationId, providerMessageId)
                .ifPresent(message -> publishPersistedMediaMessage(sellerId, conversationId, providerMessageId, message));
    }

    private void publishPersistedMediaMessage(
            UUID sellerId, UUID conversationId, String providerMessageId, ConversationMessage message) {
        var metadata = message.getSourceKind() == null ? null : InstagramSourceMetadata.fromStored(
                message.getSourceKind(), message.getSourceSubtype(), message.getAttachmentCount(), message.getContent());
        var replyMeta = AiReplyMetadata.from(message.getGenerationOutcome(), message.getFailureCategory());
        runAfterCommit(() -> doPublishMessageForConversation(new MessagePublishCommand(
                sellerId, null, conversationId, providerMessageId, message.getRole(), message.getContent(),
                message.getOccurredAt(), message.getClientSideCorrelationId(), message.getDeliveryStatus(),
                replyMeta, metadata)));
    }

    private void runAfterCommit(Runnable publisher) {
        if (isSynchronizedActiveTransaction()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    publisher.run();
                }
            });
            return;
        }
        publisher.run();
    }

    private static boolean isSynchronizedActiveTransaction() {
        return TransactionSynchronizationManager.isActualTransactionActive()
                && TransactionSynchronizationManager.isSynchronizationActive();
    }

    private void doPublishMessage(MessagePublishCommand cmd) {
        try {
            if (cmd.conversationId() != null) {
                doPublishMessageForConversation(cmd);
                return;
            }
            persistence.conversations().findBySellerIdAndCustomerPhone(cmd.sellerId(), cmd.phone())
                    .map(Conversation::getId)
                    .ifPresent(foundId -> doPublishMessageForConversation(withConversationId(cmd, foundId)));
        } catch (Exception e) {
            log.warn("Failed to resolve conversation for publish message event sellerId={} phone={} error={}",
                    cmd.sellerId(), cmd.phone(), e.getMessage());
        }
    }

    private static MessagePublishCommand withConversationId(MessagePublishCommand cmd, UUID conversationId) {
        return new MessagePublishCommand(
                cmd.sellerId(), cmd.phone(), conversationId, cmd.id(), cmd.role(), cmd.content(),
                cmd.createdAt(), cmd.correlationId(), cmd.deliveryStatus(), cmd.metadata(), cmd.sourceMetadata());
    }

    private void doPublishMessageForConversation(MessagePublishCommand cmd) {
        try {
            RealtimeDiagnostics.mark("persisted_at", cmd.sellerId(), cmd.id());
            Map<String, String> event = buildMessageEventPayload(cmd);
            String streamKey = STREAM_KEY_PREFIX + cmd.sellerId();
            RecordId recordId = persistence.redis().opsForStream().add(streamKey, event);
            trimStreamSafely(streamKey, cmd.id());
            RealtimeDiagnostics.mark("event_published_at", cmd.sellerId(), cmd.id());
            publishMessagePubSub(cmd, event, recordId);
        } catch (Exception e) {
            logMessagePublishFailure(cmd, e);
        }
    }

    private Map<String, String> buildMessageEventPayload(MessagePublishCommand cmd) throws Exception {
        ConversationDTOs.ChatMessage chatMessage = buildChatMessageDto(cmd);
        ConversationDTOs.ChatMessage enriched = cmd.phone() == null
                ? enrichProviderMedia(cmd.sellerId(), cmd.conversationId(), chatMessage)
                : chatMessage;
        String json = objectMapper.writeValueAsString(Map.of("conversationId", cmd.conversationId(), "message", enriched));
        Map<String, String> event = new HashMap<>();
        event.put("event", "message");
        event.put("data", json);
        event.put("payload", json);
        return event;
    }

    private static ConversationDTOs.ChatMessage buildChatMessageDto(MessagePublishCommand cmd) {
        InstagramSourceMetadata src = cmd.sourceMetadata();
        return new ConversationDTOs.ChatMessage(
                cmd.id(), ConversationCommands.normalizeRole(cmd.role()), cmd.content(), cmd.createdAt(),
                cmd.correlationId(), cmd.deliveryStatus(),
                cmd.metadata().generationOutcome(), cmd.metadata().failureCategory(),
                src == null ? null : src.kind().name(),
                src == null ? null : src.subtype().name(),
                src == null ? null : src.attachmentCount());
    }

    private void publishMessagePubSub(MessagePublishCommand cmd, Map<String, String> event, RecordId recordId)
            throws Exception {
        Map<String, String> pubSubEvent = new HashMap<>(event);
        if (recordId != null) {
            pubSubEvent.put("id", recordId.getValue());
        }
        persistence.redis().convertAndSend(PUB_CHANNEL_PREFIX + cmd.sellerId(), objectMapper.writeValueAsString(pubSubEvent));
        if (cmd.deliveryStatus() != null) {
            log.info("INSTAGRAM_REALTIME_PUBLISHED request_id={} timestamp={} result=PUBLISHED",
                    cmd.correlationId(), Instant.now());
        }
    }

    private static void logMessagePublishFailure(MessagePublishCommand cmd, Exception error) {
        if (cmd.deliveryStatus() != null) {
            log.warn("INSTAGRAM_REALTIME_PUBLISHED request_id={} timestamp={} result=FAILED",
                    cmd.correlationId(), Instant.now());
        } else {
            log.warn("Failed to publish message event for sellerId={} phone={}", cmd.sellerId(), cmd.phone(), error);
        }
    }

    private ConversationDTOs.ChatMessage enrichProviderMedia(
            UUID sellerId, UUID conversationId, ConversationDTOs.ChatMessage message) {
        var media = persistence.adapters().media;
        return media == null ? message : media.enrich(sellerId, conversationId, message);
    }

    private void doPublish(Conversation conversation) {
        RealtimeDiagnostics.mark("conversation_committed_at", conversation.getSellerId(), conversation.getLastMessageId());
        persistence.invalidateDashboardOverviewCache(conversation.getSellerId());
        String streamKey = STREAM_KEY_PREFIX + conversation.getSellerId();
        try {
            Map<String, String> event = buildConversationEventPayload(conversation);
            RecordId recordId = persistence.redis().opsForStream().add(streamKey, event);
            trimStreamSafely(streamKey, conversation.getId());
            if (recordId == null) {
                log.warn("Redis Stream returned null RecordId for conversationId={} streamKey={}",
                        conversation.getId(), streamKey);
                return;
            }
            log.info("Successfully published conversationId={} (status={}, lastMessageRole={}) to inbox stream",
                    conversation.getId(), conversation.getStatus(), conversation.getLastMessageRole());
            publishConversationPubSub(conversation, event, recordId);
        } catch (Exception exception) {
            log.error("Could not publish inbox stream event conversationId={} error={}",
                    conversation.getId(), exception.getMessage(), exception);
        }
    }

    private Map<String, String> buildConversationEventPayload(Conversation conversation) throws Exception {
        ConversationDTOs.ConversationSummary summary = ConversationDTOs.ConversationSummary.fromEntity(conversation, 0);
        String summaryJson = objectMapper.writeValueAsString(summary);
        Map<String, String> event = new HashMap<>();
        event.put("event", "conversation");
        event.put("data", summaryJson);
        event.put("type", "conversation.updated");
        event.put("payload", summaryJson);
        return event;
    }

    private void publishConversationPubSub(Conversation conversation, Map<String, String> event, RecordId recordId) {
        Map<String, String> pubSubEvent = new HashMap<>(event);
        pubSubEvent.put("id", recordId.getValue());
        try {
            RealtimeDiagnostics.mark("summary_published_at", conversation.getSellerId(), conversation.getLastMessageId());
            persistence.redis().convertAndSend(
                    PUB_CHANNEL_PREFIX + conversation.getSellerId(), objectMapper.writeValueAsString(pubSubEvent));
        } catch (Exception exception) {
            log.warn("Could not publish inbox Pub/Sub event conversationId={} error={}",
                    conversation.getId(), exception.getMessage());
        }
    }

    private void trimStreamSafely(String streamKey, Object itemId) {
        try {
            persistence.redis().opsForStream().trim(streamKey, 1_000L, true);
        } catch (Exception exception) {
            log.warn("Could not trim inbox stream id={} streamKey={} error={}", itemId, streamKey, exception.getMessage());
        }
    }
}
