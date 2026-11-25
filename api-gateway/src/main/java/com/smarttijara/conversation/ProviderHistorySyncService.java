package com.smarttijara.conversation;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.conversation.ConversationCommands.AiReplyHistoryEntry;
import com.smarttijara.conversation.ConversationCommands.ConversationUpsertCommand;
import com.smarttijara.conversation.ConversationCommands.HistoryAppendCommand;
import com.smarttijara.conversation.ConversationCommands.MessagePublishCommand;
import com.smarttijara.conversation.ConversationCommands.ProviderHistoryCommand;
import com.smarttijara.conversation.ConversationCommands.ProviderMessageCommand;
import com.smarttijara.instagram.InstagramSourceMetadata;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.util.StringUtils;

/** Handles Redis/PostgreSQL conversation history ingestion, provider sync, and monotonic upserts. */
@RequiredArgsConstructor
@Slf4j
class ProviderHistorySyncService {
    private static final Duration HISTORY_LIST_TTL = Duration.ofDays(30);
    private static final Duration IDEMPOTENCY_KEY_TTL = Duration.ofHours(1);
    private static final RedisScript<Long> APPEND_HISTORY_SCRIPT = new DefaultRedisScript<>(
            """
            if redis.call('SET', KEYS[1], '1', 'PX', ARGV[1], 'NX') then
              redis.call('RPUSH', KEYS[2], ARGV[3])
              redis.call('PEXPIRE', KEYS[2], ARGV[2])
              return 1
            end
            return 0
            """,
            Long.class);

    private final ConversationPersistenceGateway persistence;
    private final ConversationMessagePublisher publisher;
    private final ObjectMapper objectMapper;

    private record RedisHistoryEntry(String phone, String id, String normalizedRole, Instant created) {}

    ConversationDTOs.ConversationSummary recordProviderMessage(ProviderMessageCommand cmd) {
        validateProviderMessageCommand(cmd);
        persistence.requireInstagramSupport();
        Instant timestamp = cmd.occurredAt() != null ? cmd.occurredAt() : Instant.now();
        var repo = persistence.conversations();
        if (isNonAiSourceMissingConversation(cmd, repo)) {
            return null;
        }
        repo.insertProviderConversation(UUID.randomUUID(), cmd.sellerId(), cmd.integrationId(), cmd.externalId(), timestamp);
        Conversation conversation = repo
                .findBySellerIdAndIntegrationIdAndChannelAndProviderExternalId(
                        cmd.sellerId(), cmd.integrationId(), cmd.channel(), cmd.externalId())
                .orElseThrow(() -> new IllegalArgumentException("Instagram integration does not belong to this seller."));
        recordProviderHistory(new ProviderHistoryCommand(
                conversation, cmd.mid(), cmd.content(), cmd.role(), timestamp, null, cmd.sourceMetadata()));
        maybeEnrichCustomerProfile(conversation, cmd, timestamp);
        return ConversationDTOs.ConversationSummary.fromEntity(conversation, 0);
    }

    private static void validateProviderMessageCommand(ProviderMessageCommand cmd) {
        if (!hasValidProviderRoutingIds(cmd) || !hasValidProviderMessageBody(cmd)) {
            throw new IllegalArgumentException("Invalid Instagram provider message.");
        }
        if (cmd.sourceMetadata() != null && !"CUSTOMER".equals(cmd.role())) {
            throw new IllegalArgumentException("Invalid Instagram provider message.");
        }
    }

    private static boolean hasValidProviderRoutingIds(ProviderMessageCommand cmd) {
        if (cmd.sellerId() == null || cmd.integrationId() == null) {
            return false;
        }
        if (!"INSTAGRAM".equals(cmd.channel())) {
            return false;
        }
        return StringUtils.hasText(cmd.externalId()) && cmd.externalId().length() <= 255;
    }

    private static boolean hasValidProviderMessageBody(ProviderMessageCommand cmd) {
        if (!StringUtils.hasText(cmd.mid()) || cmd.mid().length() > 512) {
            return false;
        }
        if (cmd.content() == null) {
            return false;
        }
        return "CUSTOMER".equals(cmd.role()) || "HUMAN".equals(cmd.role());
    }

    private static boolean isNonAiSourceMissingConversation(ProviderMessageCommand cmd, ConversationRepository repo) {
        if (cmd.sourceMetadata() == null || cmd.sourceMetadata().aiSource()) {
            return false;
        }
        return repo.findBySellerIdAndIntegrationIdAndChannelAndProviderExternalId(
                cmd.sellerId(), cmd.integrationId(), cmd.channel(), cmd.externalId()).isEmpty();
    }

    private void maybeEnrichCustomerProfile(
            Conversation conversation, ProviderMessageCommand cmd, Instant timestamp) {
        var profileService = persistence.adapters().instagramCustomerProfileService;
        if (profileService == null || !"CUSTOMER".equals(cmd.role())) {
            return;
        }
        Instant profileUpdatedAt = conversation.getProfileUpdatedAt();
        if (profileUpdatedAt == null || profileUpdatedAt.isBefore(timestamp.minus(7, ChronoUnit.DAYS))) {
            profileService.enrichCustomerProfileAsync(cmd.sellerId(), conversation.getId(), cmd.externalId());
        }
    }

    void recordProviderHistory(ProviderHistoryCommand cmd) {
        if (insertProviderHistoryRow(cmd) == 0) {
            return;
        }
        if (cmd.sourceMetadata() != null && !cmd.sourceMetadata().aiSource()) {
            return;
        }
        Conversation conversation = cmd.conversation();
        boolean latestCustomerTurn = isLatestCustomerTurn(conversation, cmd.role(), cmd.occurredAt());
        updateProviderCustomerTimestamp(conversation, cmd.role(), cmd.occurredAt());
        updateProviderConversationActivity(conversation, cmd);
        Conversation saved = persistence.conversations().save(conversation);
        publishProviderMessagesAndQueueTurn(saved, cmd, latestCustomerTurn);
    }

    private int insertProviderHistoryRow(ProviderHistoryCommand cmd) {
        Conversation conv = cmd.conversation();
        var providerMessages = persistence.adapters().providerMessages;
        if (cmd.sourceMetadata() == null) {
            return providerMessages.insertIfAbsent(conv.getSellerId(), conv.getId(),
                    conv.getIntegrationId(), cmd.mid(), cmd.role(), cmd.content(), cmd.occurredAt(), cmd.correlationId());
        }
        return providerMessages.insertWithSourceMetadata(conv.getSellerId(), conv.getId(),
                conv.getIntegrationId(), cmd.mid(), cmd.role(), cmd.content(), cmd.occurredAt(), cmd.correlationId(),
                cmd.sourceMetadata().kind().name(), cmd.sourceMetadata().subtype().name(), cmd.sourceMetadata().attachmentCount());
    }

    private static boolean isLatestCustomerTurn(Conversation conversation, String role, Instant occurredAt) {
        if (!"CUSTOMER".equals(role)) {
            return false;
        }
        return conversation.getLastCustomerMessageAt() == null
                || !occurredAt.isBefore(conversation.getLastCustomerMessageAt());
    }

    private static void updateProviderCustomerTimestamp(Conversation conversation, String role, Instant occurredAt) {
        if (!"CUSTOMER".equals(role)) {
            return;
        }
        if (conversation.getLastCustomerMessageAt() == null || occurredAt.isAfter(conversation.getLastCustomerMessageAt())) {
            conversation.setLastCustomerMessageAt(occurredAt);
        }
    }

    private void updateProviderConversationActivity(Conversation conversation, ProviderHistoryCommand cmd) {
        if (conversation.getLastActivity() != null && cmd.occurredAt().isBefore(conversation.getLastActivity())) {
            return;
        }
        conversation.setLastMessage(cmd.content());
        conversation.setLastMessageRole(cmd.role());
        conversation.setLastMessageId(cmd.mid());
        if (!"CUSTOMER".equals(cmd.role()) || !MessageClassifier.HUMAN_TAKEN.equals(conversation.getStatus())) {
            conversation.setLastActivity(cmd.occurredAt());
        }
        applyProviderConversationStatus(conversation, cmd);
    }

    private void applyProviderConversationStatus(Conversation conversation, ProviderHistoryCommand cmd) {
        if ("HUMAN".equals(cmd.role())) {
            conversation.setStatus(MessageClassifier.HUMAN_TAKEN);
            return;
        }
        if (!isAiEligibleStatus(conversation.getStatus())) {
            return;
        }
        if (!persistence.isInstagramAiEnabled(conversation.getSellerId())) {
            conversation.setStatus(MessageClassifier.HUMAN_TAKEN);
            return;
        }
        if (cmd.sourceMetadata() == null || cmd.sourceMetadata().semanticText()) {
            classifyProviderMessage(conversation, cmd.content());
        }
    }

    private static void classifyProviderMessage(Conversation conversation, String content) {
        String classification = MessageClassifier.classify(content);
        String current = conversation.getStatus();
        if (MessageClassifier.REQUIRES_ATTENTION.equals(classification)) {
            conversation.setStatus(classification);
            conversation.setPriorityScore(Math.max(
                    ConversationCommands.safePriority(conversation),
                    MessageClassifier.priorityDelta(classification)));
            return;
        }
        if (!MessageClassifier.HOT_LEAD.equals(current) && !MessageClassifier.ORDER_CONFIRMED.equals(current)) {
            conversation.setStatus(classification);
        }
        if (!MessageClassifier.ORDER_CONFIRMED.equals(current)) {
            conversation.setPriorityScore(Math.max(
                    ConversationCommands.safePriority(conversation),
                    MessageClassifier.priorityDelta(classification)));
        }
    }

    private void publishProviderMessagesAndQueueTurn(
            Conversation saved, ProviderHistoryCommand cmd, boolean latestCustomerTurn) {
        publisher.publishMessage(new MessagePublishCommand(
                saved.getSellerId(), null, saved.getId(), cmd.mid(), cmd.role(), cmd.content(),
                cmd.occurredAt(), cmd.correlationId(), null, AiReplyMetadata.LEGACY, cmd.sourceMetadata()));
        publisher.publish(saved);
        queueTurnIfEligible(saved, cmd, latestCustomerTurn);
    }

    private void queueTurnIfEligible(Conversation saved, ProviderHistoryCommand cmd, boolean latestCustomerTurn) {
        if (!latestCustomerTurn || persistence.adapters().aiTurns == null) {
            return;
        }
        if (isQueueEligibleStatus(saved.getStatus())) {
            persistence.adapters().aiTurns.queue(saved.getSellerId(), saved.getId(), cmd.mid());
        }
    }

    private static boolean isAiEligibleStatus(String status) {
        return MessageClassifier.isAiManagedStatus(status);
    }

    private static boolean isQueueEligibleStatus(String status) {
        return isAiEligibleStatus(status) || MessageClassifier.HUMAN_TAKEN.equals(status);
    }

    ConversationDTOs.ConversationSummary recordAiReply(AiReplyHistoryEntry entry) {
        String phone = ConversationCommands.normalizePhone(entry.customerPhone());
        Conversation conversation = persistence.conversations()
                .findBySellerIdAndCustomerPhone(entry.sellerId(), phone)
                .orElseThrow(() -> new IllegalArgumentException("Conversation not found for AI reply."));
        String storedId = appendHistory(new HistoryAppendCommand(
                conversation.getSellerId(), phone, "AI", entry.agentReply(), entry.messageId(),
                null, conversation.getId(), null, entry.metadata()));
        conversation.setLastMessage(entry.agentReply());
        conversation.setLastMessageRole("AI");
        conversation.setLastMessageId(storedId);
        conversation.setLastActivity(Instant.now());
        Conversation saved = persistence.conversations().save(conversation);
        publisher.publish(saved);
        return ConversationDTOs.ConversationSummary.fromEntity(saved, 0);
    }

    ConversationDTOs.ConversationSummary recordMerchantReply(UUID sellerId, String customerPhone, String merchantReply) {
        if (!StringUtils.hasText(merchantReply)) {
            throw new IllegalArgumentException("Merchant reply must not be blank.");
        }
        String phone = ConversationCommands.normalizePhone(customerPhone);
        String trimmedReply = merchantReply.trim();
        Instant now = Instant.now();
        Conversation conversation = persistence.findOwnedWhatsAppConversationForMutation(sellerId, phone)
                .orElseGet(() -> newMerchantConversation(sellerId, phone, now));
        if (ConversationCommands.isSameLastMessage(conversation, new ConversationCommands.MessageSignature("HUMAN", trimmedReply))) {
            log.debug("Skipping duplicate merchant reply sellerId={} phone={}", sellerId, phone);
            return ConversationDTOs.ConversationSummary.fromEntity(conversation, 0);
        }
        String messageId = appendHistory(new HistoryAppendCommand(
                conversation.getSellerId(), phone, "HUMAN", trimmedReply, null, null,
                conversation.getId(), null, AiReplyMetadata.LEGACY));
        updateMerchantReplyFields(conversation, trimmedReply, messageId, now);
        Conversation saved = persistence.persistConversation(conversation);
        persistence.cancelPendingAi(saved);
        publisher.publish(saved);
        return ConversationDTOs.ConversationSummary.fromEntity(saved, 0);
    }

    private Conversation newMerchantConversation(UUID sellerId, String phone, Instant now) {
        persistence.ensureSellerExists(sellerId);
        Conversation created = new Conversation();
        created.setSellerId(sellerId);
        created.setCustomerPhone(phone);
        created.setPriorityScore(0);
        created.setStatus(MessageClassifier.HUMAN_TAKEN);
        created.setLastActivity(now);
        return created;
    }

    private static void updateMerchantReplyFields(
            Conversation conversation, String trimmedReply, String messageId, Instant now) {
        conversation.setLastMessage(trimmedReply);
        conversation.setLastMessageRole("HUMAN");
        conversation.setLastMessageId(messageId);
        conversation.setStatus(MessageClassifier.HUMAN_TAKEN);
        conversation.setLastActivity(now);
    }

    ConversationDTOs.ConversationSummary upsert(ConversationUpsertCommand cmd) {
        if (!StringUtils.hasText(cmd.customerPhone())) {
            throw new IllegalArgumentException("Customer phone is required.");
        }
        String phone = ConversationCommands.normalizePhone(cmd.customerPhone());
        String normalizedStatus = MessageClassifier.normalizeStatus(cmd.status());
        Conversation conversation = persistence.findOwnedWhatsAppConversationForMutation(cmd.sellerId(), phone)
                .orElseGet(() -> newUpsertConversation(cmd.sellerId(), phone));
        if (!isFreshCustomerMessage(conversation, cmd) && isFrozenForUpsert(conversation.getStatus())) {
            return ConversationDTOs.ConversationSummary.fromEntity(conversation, 0);
        }
        applyUpsertFieldsAndHistory(conversation, cmd, phone);
        applyMonotonicUpsertStatus(conversation, normalizedStatus);
        if (!MessageClassifier.ORDER_CONFIRMED.equals(conversation.getStatus())) {
            conversation.setPriorityScore(Math.max(0,
                    ConversationCommands.safePriority(conversation) + cmd.priorityDelta()));
        }
        conversation.setLastActivity(Instant.now());
        Conversation saved = persistence.persistConversation(conversation);
        publisher.publish(saved);
        return ConversationDTOs.ConversationSummary.fromEntity(saved, 0);
    }

    private Conversation newUpsertConversation(UUID sellerId, String phone) {
        persistence.ensureSellerExists(sellerId);
        Conversation created = new Conversation();
        created.setSellerId(sellerId);
        created.setCustomerPhone(phone);
        created.setPriorityScore(0);
        created.setStatus(MessageClassifier.AI_HANDLING);
        return created;
    }

    private static boolean isFreshCustomerMessage(Conversation conversation, ConversationUpsertCommand cmd) {
        if (!"CUSTOMER".equalsIgnoreCase(cmd.lastMessageRole()) || !StringUtils.hasText(cmd.lastMessage())) {
            return false;
        }
        if (!Boolean.FALSE.equals(cmd.recordHistory())) {
            return true;
        }
        return isNewBatchedPreviewMessage(conversation, cmd);
    }

    private static boolean isNewBatchedPreviewMessage(Conversation conversation, ConversationUpsertCommand cmd) {
        if (!StringUtils.hasText(cmd.messageId()) || cmd.messageId().equals(conversation.getLastMessageId())) {
            return false;
        }
        return cmd.createdAt() == null
                || conversation.getLastActivity() == null
                || cmd.createdAt().isAfter(conversation.getLastActivity());
    }

    private static boolean isFrozenForUpsert(String status) {
        return MessageClassifier.HUMAN_TAKEN.equals(status) || MessageClassifier.RESOLVED.equals(status);
    }

    private void applyUpsertFieldsAndHistory(Conversation conversation, ConversationUpsertCommand cmd, String phone) {
        if (StringUtils.hasText(cmd.customerName())) {
            conversation.setCustomerName(ConversationCommands.truncateCustomerName(cmd.customerName()));
        }
        if (StringUtils.hasText(cmd.lastMessage())) {
            conversation.setLastMessage(cmd.lastMessage().trim());
        }
        if (StringUtils.hasText(cmd.lastMessageRole())) {
            conversation.setLastMessageRole(cmd.lastMessageRole().trim().toUpperCase());
        }
        recordUpsertHistoryIfRequested(conversation, cmd, phone);
    }

    private void recordUpsertHistoryIfRequested(Conversation conversation, ConversationUpsertCommand cmd, String phone) {
        if (!StringUtils.hasText(cmd.lastMessage()) || !StringUtils.hasText(cmd.lastMessageRole())) {
            return;
        }
        if (!Boolean.FALSE.equals(cmd.recordHistory())) {
            String msgId = appendHistory(new HistoryAppendCommand(
                    conversation.getSellerId(), phone, cmd.lastMessageRole().trim().toUpperCase(),
                    cmd.lastMessage().trim(), cmd.messageId(), cmd.createdAt(),
                    conversation.getId(), null, AiReplyMetadata.LEGACY));
            conversation.setLastMessageId(msgId);
        } else if (StringUtils.hasText(cmd.messageId())) {
            conversation.setLastMessageId(cmd.messageId());
        }
    }

    private static void applyMonotonicUpsertStatus(Conversation conversation, String normalizedStatus) {
        String current = conversation.getStatus();
        if (MessageClassifier.HUMAN_TAKEN.equals(current) || MessageClassifier.REQUIRES_ATTENTION.equals(current)) {
            return;
        }
        if (MessageClassifier.HOT_LEAD.equals(current) || MessageClassifier.ORDER_CONFIRMED.equals(current)) {
            if (MessageClassifier.REQUIRES_ATTENTION.equals(normalizedStatus)) {
                conversation.setStatus(MessageClassifier.REQUIRES_ATTENTION);
            }
            return;
        }
        conversation.setStatus(normalizedStatus);
    }

    String appendHistory(HistoryAppendCommand cmd) {
        String phone = ConversationCommands.normalizePhone(cmd.customerPhone());
        String id = StringUtils.hasText(cmd.messageId()) ? cmd.messageId().trim() : UUID.randomUUID().toString();
        String normalizedRole = ConversationCommands.normalizeRole(cmd.role());
        Instant created = cmd.createdAt() != null ? cmd.createdAt() : Instant.now();
        RedisHistoryEntry entry = new RedisHistoryEntry(phone, id, normalizedRole, created);
        if (!tryAppendRedisHistory(cmd, entry)) {
            return id;
        }
        RealtimeDiagnostics.mark("history_persisted_at", cmd.sellerId(), id);
        publisher.publishMessage(new MessagePublishCommand(
                cmd.sellerId(), phone, cmd.conversationId(), id, normalizedRole, cmd.content(),
                created, cmd.clientSideCorrelationId(), null, cmd.metadata(), null));
        return id;
    }

    private boolean tryAppendRedisHistory(HistoryAppendCommand cmd, RedisHistoryEntry entry) {
        try {
            String payload = serializeHistoryPayload(cmd, entry);
            var scope = new ConversationCommands.SessionScope(cmd.sellerId(), entry.phone());
            Long result = persistence.redis().execute(
                    APPEND_HISTORY_SCRIPT,
                    List.of(ConversationCommands.historyMessageIdKey(new ConversationCommands.HistoryMessageKeySpec(scope, entry.id())),
                            ConversationCommands.historyKey(scope)),
                    Long.toString(IDEMPOTENCY_KEY_TTL.toMillis()),
                    Long.toString(HISTORY_LIST_TTL.toMillis()),
                    payload);
            if (!Long.valueOf(1L).equals(result)) {
                log.debug("Skipping duplicate conversation message sellerId={} phone={} messageId={}",
                        cmd.sellerId(), entry.phone(), entry.id());
                return false;
            }
            return true;
        } catch (Exception exception) {
            log.warn("Could not append conversation history sellerId={} phone={} error={}",
                    cmd.sellerId(), entry.phone(), exception.getMessage());
            return false;
        }
    }

    private String serializeHistoryPayload(HistoryAppendCommand cmd, RedisHistoryEntry entry) throws Exception {
        Map<String, Object> history = new HashMap<>(Map.of(
                "id", entry.id(),
                "messageId", entry.id(),
                "role", entry.normalizedRole(),
                "content", cmd.content(),
                "createdAt", entry.created().toString()));
        if (!cmd.metadata().legacy()) {
            history.put("generationOutcome", cmd.metadata().generationOutcome());
        }
        if (cmd.metadata().failureCategory() != null) {
            history.put("failureCategory", cmd.metadata().failureCategory());
        }
        return objectMapper.writeValueAsString(history);
    }
}
