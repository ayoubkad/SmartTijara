package com.smarttijara.conversation;

import static com.smarttijara.conversation.ConversationStreamConstants.PUB_CHANNEL_PREFIX;
import static com.smarttijara.conversation.ConversationStreamConstants.STREAM_KEY_PREFIX;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.auth.Seller;
import com.smarttijara.auth.SellerRepository;
import com.smarttijara.auth.AuthDTOs;
import com.smarttijara.common.LogSanitizer;
import com.smarttijara.common.CustomerMessageSanitizer;
import com.smarttijara.common.PhoneNormalizer;
import com.smarttijara.instagram.InstagramCustomerProfileService;
import com.smarttijara.instagram.InstagramSourceMetadata;
import com.smarttijara.webhook.EvolutionApiService;
import com.smarttijara.order.WhatsAppPurchaseService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.StringUtils;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.web.server.ResponseStatusException;

@Slf4j
@Service
@RequiredArgsConstructor
public class ConversationService {

    private static final Duration HISTORY_LIST_TTL = Duration.ofDays(30);
    private static final Duration IDEMPOTENCY_KEY_TTL = Duration.ofHours(1);
    private static final int DEFAULT_HISTORY_LIMIT = 20;
    private static final int MAX_HISTORY_LIMIT = 50;
    private static final String TERMINAL_FAILURE_LAST_MESSAGE = "⚠️ فشل الرد الآلي - يتطلب تدخل بشري";
    private static final String PREVIOUS_STATUS_KEY_PREFIX = "smarttijara:conversation:previous-status:";
    private static final String DASHBOARD_OVERVIEW_CACHE_KEY_PREFIX = "smarttijara:dashboard:overview:v6:";
    private static final RedisScript<Long> APPEND_HISTORY_SCRIPT = new DefaultRedisScript<>(
            """
            if redis.call('SET', KEYS[1], '1', 'PX', ARGV[1], 'NX') then
              redis.call('RPUSH', KEYS[2], ARGV[3])
              redis.call('PEXPIRE', KEYS[2], ARGV[2])
              return 1
            end
            return 0
            """,
            Long.class
    );
    private static final RedisScript<Long> CANCEL_WHATSAPP_BATCH_SCRIPT = new DefaultRedisScript<>(
            """
            local epoch = redis.call('INCR', KEYS[1])
            redis.call('DEL', KEYS[2], KEYS[3])
            redis.call('SREM', KEYS[4], KEYS[2])
            return epoch
            """, Long.class);

    private final ConversationRepository conversationRepository;
    private final SellerRepository sellerRepository;
    private final StringRedisTemplate redisTemplate;
    private final EvolutionApiService evolutionApiService;
    private final ObjectMapper objectMapper;

    private ConversationMessageRepository providerMessages;
    private InstagramMessagingGateway instagramMessagingGateway;
    private ConversationAiTurnService aiTurns;
    private AiReplyMetrics replyMetrics;
    private ConversationMediaRepository media;
    private WhatsAppPurchaseService whatsAppPurchases;
    private org.springframework.jdbc.core.JdbcTemplate outboundJdbc;
    private org.springframework.transaction.support.TransactionTemplate outboundTransaction;

    @Autowired
    public void setWhatsAppOutboundPersistence(org.springframework.jdbc.core.JdbcTemplate jdbc,
            org.springframework.transaction.PlatformTransactionManager manager) {
        outboundJdbc = jdbc;
        outboundTransaction = new org.springframework.transaction.support.TransactionTemplate(manager);
        outboundTransaction.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }


    @Autowired(required = false)
    public void setWhatsAppPurchases(WhatsAppPurchaseService whatsAppPurchases) { this.whatsAppPurchases = whatsAppPurchases; }

    @Autowired(required = false)
    public void setMedia(ConversationMediaRepository media) { this.media = media; }

    @Autowired(required = false)
    public void setReplyMetrics(AiReplyMetrics replyMetrics) { this.replyMetrics = replyMetrics; }

    @Autowired(required = false)
    public void setProviderAiSupport(ConversationAiTurnService aiTurns) {
        this.aiTurns = aiTurns;
    }

    /** Optional adapter injection preserves the existing WhatsApp-only constructor. */
    @Autowired(required = false)
    public void setInstagramSupport(ConversationMessageRepository providerMessages,
            InstagramMessagingGateway instagramMessagingGateway) {
        this.providerMessages = providerMessages;
        this.instagramMessagingGateway = instagramMessagingGateway;
    }

    private InstagramCustomerProfileService instagramCustomerProfileService;

    @Autowired(required = false)
    public void setInstagramCustomerProfileService(InstagramCustomerProfileService instagramCustomerProfileService) {
        this.instagramCustomerProfileService = instagramCustomerProfileService;
    }

    @Value("${smarttijara.conversation.auto-release-minutes:5}")
    private int autoReleaseMinutes;

    @Transactional(readOnly = true)
    public Page<ConversationDTOs.ConversationSummary> list(UUID sellerId, String status, int page, int size) {
        return list(sellerId, status, page, size, null);
    }

    @Transactional(readOnly = true)
    public Page<ConversationDTOs.ConversationSummary> list(UUID sellerId, String status, int page, int size,
            @Nullable String channel) {
        validateChannelFilter(channel);
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), 100);
        PageRequest pageable = PageRequest.of(safePage, safeSize);

        Page<Conversation> conversations;
        if (!StringUtils.hasText(status) || MessageClassifier.ALL.equalsIgnoreCase(status)) {
            conversations = channel == null
                    ? conversationRepository.findBySellerIdOrderByLastActivityDesc(sellerId, pageable)
                    : conversationRepository.findBySellerIdAndChannelOrderByLastActivityDescIdDesc(
                            sellerId, channel, pageable);
        } else {
            String normalizedStatus = MessageClassifier.normalizeStatus(status);
            conversations = channel == null
                    ? conversationRepository.findBySellerIdAndStatusOrderByPriorityScoreDescLastActivityDesc(
                            sellerId, normalizedStatus, pageable)
                    : conversationRepository.findBySellerIdAndChannelAndStatusOrderByPriorityScoreDescLastActivityDescIdDesc(
                            sellerId, channel, normalizedStatus, pageable);
        }

        return conversations.map(conversation -> ConversationDTOs.ConversationSummary.fromEntity(conversation, 0));
    }

    @Transactional(readOnly = true)
    public ConversationDTOs.ConversationCounts counts(UUID sellerId) {
        return counts(sellerId, null);
    }

    @Transactional(readOnly = true)
    public ConversationDTOs.ConversationCounts counts(UUID sellerId, @Nullable String channel) {
        validateChannelFilter(channel);
        Map<String, Long> grouped = new HashMap<>();
        List<ConversationRepository.StatusCountProjection> rows = channel == null
                ? conversationRepository.countBySellerIdGroupByStatus(sellerId)
                : conversationRepository.countBySellerIdAndChannelGroupByStatus(sellerId, channel);
        for (ConversationRepository.StatusCountProjection row : rows) {
            grouped.merge(row.getStatus(), row.getCount(), Long::sum);
        }
        long requiresAttention = grouped.getOrDefault(MessageClassifier.REQUIRES_ATTENTION, 0L);
        long hotLead = grouped.getOrDefault(MessageClassifier.HOT_LEAD, 0L);
        long aiHandling = grouped.getOrDefault(MessageClassifier.AI_HANDLING, 0L);
        long humanTaken = grouped.getOrDefault(MessageClassifier.HUMAN_TAKEN, 0L);
        long resolved = grouped.getOrDefault(MessageClassifier.RESOLVED, 0L);
        long all = requiresAttention + hotLead + aiHandling + humanTaken + resolved;
        return new ConversationDTOs.ConversationCounts(all, requiresAttention, hotLead, aiHandling, humanTaken, resolved);
    }

    private static void validateChannelFilter(@Nullable String channel) {
        if (channel != null && !"WHATSAPP".equals(channel) && !"INSTAGRAM".equals(channel)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "INVALID_CONVERSATION_CHANNEL");
        }
    }

    @Transactional(readOnly = true)
    public ConversationDTOs.ConversationDetail detail(UUID sellerId, UUID conversationId, String before, int limit) {
        Conversation conversation = findOwnedConversation(sellerId, conversationId);
        HistoryPage history = conversation.isInstagram()
                ? readProviderHistory(conversation, before, limit)
                : readHistory(conversation.getSellerId(), conversation.getCustomerPhone(), before, limit);
        List<ConversationDTOs.ChatMessage> messages = new ArrayList<>(history.messages());
        if (messages.isEmpty() && StringUtils.hasText(conversation.getLastMessage()) && !StringUtils.hasText(before)) {
            String role = normalizeRole(conversation.getLastMessageRole());
            String id = StringUtils.hasText(conversation.getLastMessageId())
                    ? conversation.getLastMessageId()
                    : UUID.randomUUID().toString();
            Instant timestamp = conversation.getLastActivity() != null ? conversation.getLastActivity() : conversation.getUpdatedAt();
            if (conversation.isInstagram() && "CUSTOMER".equals(role)) {
                var sourceMetadata = InstagramSourceMetadata.fromStored(null, null, null, conversation.getLastMessage());
                String displayed = InstagramSourceMetadata.LEGACY_ATTACHMENT_PLACEHOLDER.equals(conversation.getLastMessage())
                        ? sourceMetadata.displayLabel() : conversation.getLastMessage();
                messages.add(new ConversationDTOs.ChatMessage(id, role, displayed, timestamp, null, null, null, null,
                        sourceMetadata.kind().name(), sourceMetadata.subtype().name(), sourceMetadata.attachmentCount()));
            } else messages.add(new ConversationDTOs.ChatMessage(id, role, conversation.getLastMessage(), timestamp, null));
        }
        return new ConversationDTOs.ConversationDetail(
                ConversationDTOs.ConversationSummary.fromEntity(conversation, 0),
                messages,
                history.nextCursor()
        );
    }

    @Transactional
    public ConversationDTOs.ConversationSummary takeover(UUID sellerId, UUID conversationId) {
        Conversation conversation = findOwnedConversationForMutation(sellerId, conversationId);
        if (!MessageClassifier.HUMAN_TAKEN.equals(conversation.getStatus())) {
            conversation.setPreviousStatus(conversation.getStatus());
            conversation.setStatus(MessageClassifier.HUMAN_TAKEN);
        }
        conversation.setLastActivity(Instant.now());
        cancelPendingAi(conversation);
        Conversation saved = conversationRepository.save(conversation);
        publish(saved);
        return ConversationDTOs.ConversationSummary.fromEntity(saved, 0);
    }

    @Transactional
    public ConversationDTOs.ConversationSummary sendMessage(UUID sellerId, UUID conversationId, String message, String clientSideCorrelationId) {
        if (!StringUtils.hasText(message)) {
            throw new IllegalArgumentException("Message must not be blank.");
        }

        Conversation conversation = findOwnedConversationForMutation(sellerId, conversationId);
        if (!MessageClassifier.HUMAN_TAKEN.equals(conversation.getStatus())) {
            throw new IllegalArgumentException("Conversation must be taken over before sending a manual reply.");
        }

        String customerMessage = CustomerMessageSanitizer.forCustomer(message.trim());
        if (conversation.isInstagram()) {
            requireInstagramSupport();
            String messageId = instagramMessagingGateway.sendText(sellerId, conversation.getIntegrationId(),
                    conversation.getProviderExternalId(), customerMessage, conversation.getLastCustomerMessageAt());
            if (!StringUtils.hasText(messageId) || messageId.length() > 512) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "INSTAGRAM_INVALID_MESSAGE_ID");
            }
            recordProviderHistory(conversation, messageId, customerMessage, "HUMAN", Instant.now(), clientSideCorrelationId);
            return ConversationDTOs.ConversationSummary.fromEntity(conversation, 0);
        }

        requireWhatsAppAvailable(sellerId);
        evolutionApiService.sendTextMessage(sellerId, toRemoteJid(conversation.getCustomerPhone()), customerMessage);
        String messageId = appendHistory(
                conversation.getSellerId(),
                conversation.getCustomerPhone(),
                "HUMAN",
                customerMessage,
                null,
                null,
                conversation.getId(),
                clientSideCorrelationId
        );

        conversation.setLastMessage(customerMessage);
        conversation.setLastMessageRole("HUMAN");
        conversation.setLastMessageId(messageId);
        conversation.setLastActivity(Instant.now());
        Conversation saved = conversationRepository.save(conversation);
        publish(saved);
        return ConversationDTOs.ConversationSummary.fromEntity(saved, 0);
    }

    /** Called only after the provider adapter has resolved the stored integration owner. */
    @Transactional
    public ConversationDTOs.ConversationSummary recordProviderMessage(UUID sellerId, UUID integrationId,
            String channel, String externalId, String mid, String content, String role, Instant occurredAt) {
        return recordProviderMessage(sellerId, integrationId, channel, externalId, mid, content, role, occurredAt, null);
    }

    @Transactional
    public ConversationDTOs.ConversationSummary recordProviderMessage(UUID sellerId, UUID integrationId,
            String channel, String externalId, String mid, String content, String role, Instant occurredAt,
            InstagramSourceMetadata sourceMetadata) {
        if (sellerId == null || integrationId == null || !"INSTAGRAM".equals(channel)
                || !StringUtils.hasText(externalId) || externalId.length() > 255
                || !StringUtils.hasText(mid) || mid.length() > 512 || content == null
                || !("CUSTOMER".equals(role) || "HUMAN".equals(role))
                || (sourceMetadata != null && !"CUSTOMER".equals(role))) {
            throw new IllegalArgumentException("Invalid Instagram provider message.");
        }
        requireInstagramSupport();
        Instant timestamp = occurredAt != null ? occurredAt : Instant.now();
        if (sourceMetadata != null && !sourceMetadata.aiSource()
                && conversationRepository.findBySellerIdAndIntegrationIdAndChannelAndProviderExternalId(
                        sellerId, integrationId, channel, externalId).isEmpty()) {
            // The normalized inbox remains durable. Metadata alone must not invent a business conversation.
            return null;
        }
        conversationRepository.insertProviderConversation(UUID.randomUUID(), sellerId, integrationId,
                externalId, timestamp);
        Conversation conversation = conversationRepository
                .findBySellerIdAndIntegrationIdAndChannelAndProviderExternalId(sellerId, integrationId, channel, externalId)
                .orElseThrow(() -> new IllegalArgumentException("Instagram integration does not belong to this seller."));
        recordProviderHistory(conversation, mid, content, role, timestamp, null, sourceMetadata);

        if (instagramCustomerProfileService != null && "CUSTOMER".equals(role)) {
            Instant profileUpdatedAt = conversation.getProfileUpdatedAt();
            boolean isMissingOrStale = profileUpdatedAt == null
                    || profileUpdatedAt.isBefore(timestamp.minus(7, ChronoUnit.DAYS));
            if (isMissingOrStale) {
                instagramCustomerProfileService.enrichCustomerProfileAsync(sellerId, conversation.getId(), externalId);
            }
        }

        return ConversationDTOs.ConversationSummary.fromEntity(conversation, 0);
    }

    private void recordProviderHistory(Conversation conversation, String mid, String content, String role,
            Instant occurredAt, String correlationId) {
        recordProviderHistory(conversation, mid, content, role, occurredAt, correlationId, null);
    }

    private void recordProviderHistory(Conversation conversation, String mid, String content, String role,
            Instant occurredAt, String correlationId, InstagramSourceMetadata sourceMetadata) {
        int inserted = sourceMetadata == null
                ? providerMessages.insertIfAbsent(conversation.getSellerId(), conversation.getId(),
                    conversation.getIntegrationId(), mid, role, content, occurredAt, correlationId)
                : providerMessages.insertWithSourceMetadata(conversation.getSellerId(), conversation.getId(),
                    conversation.getIntegrationId(), mid, role, content, occurredAt, correlationId,
                    sourceMetadata.kind().name(), sourceMetadata.subtype().name(), sourceMetadata.attachmentCount());
        if (inserted == 0) {
            return;
        }
        if (sourceMetadata != null && !sourceMetadata.aiSource()) {
            // Provider metadata remains in durable history. Ordinary message SSE advances the UI's
            // customer activity, so auxiliary events must not use that semantic publication path.
            return;
        }
        boolean latestCustomerTurn = "CUSTOMER".equals(role)
                && (conversation.getLastCustomerMessageAt() == null
                    || !occurredAt.isBefore(conversation.getLastCustomerMessageAt()));
        if ("CUSTOMER".equals(role) && (conversation.getLastCustomerMessageAt() == null
                || occurredAt.isAfter(conversation.getLastCustomerMessageAt()))) {
            conversation.setLastCustomerMessageAt(occurredAt);
        }
        if (conversation.getLastActivity() == null || !occurredAt.isBefore(conversation.getLastActivity())) {
            conversation.setLastMessage(content);
            conversation.setLastMessageRole(role);
            conversation.setLastMessageId(mid);
            if (!"CUSTOMER".equals(role) || !MessageClassifier.HUMAN_TAKEN.equals(conversation.getStatus())) {
                conversation.setLastActivity(occurredAt);
            }
            if ("HUMAN".equals(role)) {
                conversation.setStatus(MessageClassifier.HUMAN_TAKEN);
            } else if (MessageClassifier.AI_HANDLING.equals(conversation.getStatus())
                    || MessageClassifier.HOT_LEAD.equals(conversation.getStatus())) {
                if (!isInstagramAiEnabled(conversation.getSellerId())) {
                    conversation.setStatus(MessageClassifier.HUMAN_TAKEN);
                } else if (sourceMetadata == null || sourceMetadata.semanticText()) {
                    String classification = MessageClassifier.classify(content);
                    if (!MessageClassifier.HOT_LEAD.equals(conversation.getStatus())
                            || MessageClassifier.REQUIRES_ATTENTION.equals(classification)) {
                        conversation.setStatus(classification);
                    }
                    conversation.setPriorityScore(Math.max(safePriority(conversation.getPriorityScore()),
                            MessageClassifier.priorityDelta(classification)));
                }
            }
        }
        Conversation saved = conversationRepository.save(conversation);
        if (sourceMetadata == null) publishMessage(saved.getSellerId(), null, saved.getId(), mid, role,
                content, occurredAt, correlationId);
        else publishMessage(saved.getSellerId(), null, saved.getId(), mid, role,
                content, occurredAt, correlationId, null, AiReplyMetadata.LEGACY, sourceMetadata);
        publish(saved);
        if (latestCustomerTurn && aiTurns != null
                && (MessageClassifier.AI_HANDLING.equals(saved.getStatus())
                    || MessageClassifier.HOT_LEAD.equals(saved.getStatus())
                    || MessageClassifier.HUMAN_TAKEN.equals(saved.getStatus()))) {
            aiTurns.queue(saved.getSellerId(), saved.getId(), mid);
        }
    }

    private void requireInstagramSupport() {
        if (providerMessages == null || instagramMessagingGateway == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "INSTAGRAM_UNAVAILABLE");
        }
    }

    /** Publication boundary for an AI reply already durably stored by the provider adapter. */
    public void publishProviderAiUpdate(Conversation conversation, String mid, String content,
            String deliveryStatus, Instant occurredAt, String requestId) {
        publishProviderAiUpdate(conversation, mid, content, deliveryStatus, occurredAt, requestId, AiReplyMetadata.LEGACY);
    }

    public void publishProviderAiUpdate(Conversation conversation, String mid, String content,
            String deliveryStatus, Instant occurredAt, String requestId, AiReplyMetadata metadata) {
        if ("SENT".equals(deliveryStatus)) {
            conversation.setLastMessage(content);
            conversation.setLastMessageRole("AI");
            conversation.setLastMessageId(mid);
            conversation.setLastActivity(Instant.now());
        }
        Conversation saved = conversationRepository.save(conversation);
        publishMessage(saved.getSellerId(), null, saved.getId(), mid, "AI",
                content, occurredAt, requestId, deliveryStatus, metadata);
        publish(saved);
    }

    public void publishProviderConversationUpdate(Conversation conversation) {
        publish(conversationRepository.save(conversation));
    }

    @Transactional
    public ConversationDTOs.ConversationSummary recordAiReply(UUID sellerId, String customerPhone, String agentReply) {
        return recordAiReply(sellerId, customerPhone, agentReply, AiReplyMetadata.LEGACY);
    }

    @Transactional
    public ConversationDTOs.ConversationSummary recordAiReply(UUID sellerId, String customerPhone, String agentReply,
            AiReplyMetadata metadata) {
        String phone = normalizePhone(customerPhone);
        Conversation conversation = conversationRepository
                .findBySellerIdAndCustomerPhone(sellerId, phone)
                .orElseThrow(() -> new IllegalArgumentException("Conversation not found for AI reply."));

        String messageId = appendHistory(conversation.getSellerId(), phone, "AI", agentReply, null, null, conversation.getId(), null, metadata);
        conversation.setLastMessage(agentReply);
        conversation.setLastMessageRole("AI");
        conversation.setLastMessageId(messageId);
        conversation.setLastActivity(Instant.now());
        Conversation saved = conversationRepository.save(conversation);
        publish(saved);
        return ConversationDTOs.ConversationSummary.fromEntity(saved, 0);
    }

    /** Serialize the send boundary with human takeover; only provider-accepted replies become AI history. */
    public boolean dispatchWhatsAppAiReply(UUID sellerId, String customerPhone, String reply,
            @Nullable String mediaUrl, @Nullable String mediaType, boolean escalationNotice) {
        return dispatchWhatsAppAiReply(sellerId, customerPhone, reply, mediaUrl, mediaType, escalationNotice, null, null);
    }

    public boolean dispatchWhatsAppAiReply(UUID sellerId, String customerPhone, String reply,
            @Nullable String mediaUrl, @Nullable String mediaType, boolean escalationNotice,
            @Nullable UUID expectedConversationId, @Nullable Long expectedAiEpoch) {
        return dispatchWhatsAppAiReply(sellerId, customerPhone, reply, mediaUrl, mediaType, escalationNotice,
                expectedConversationId, expectedAiEpoch, AiReplyMetadata.LEGACY);
    }

    public boolean dispatchWhatsAppAiReply(UUID sellerId, String customerPhone, String reply,
            @Nullable String mediaUrl, @Nullable String mediaType, boolean escalationNotice,
            @Nullable UUID expectedConversationId, @Nullable Long expectedAiEpoch, AiReplyMetadata metadata) {
        return dispatchWhatsAppAiReply(sellerId, customerPhone, reply, mediaUrl, mediaType, escalationNotice,
                expectedConversationId, expectedAiEpoch, metadata, null);
    }

    public boolean dispatchWhatsAppAiReply(UUID sellerId, String customerPhone, String reply,
            @Nullable String mediaUrl, @Nullable String mediaType, boolean escalationNotice,
            @Nullable UUID expectedConversationId, @Nullable Long expectedAiEpoch, AiReplyMetadata metadata,
            @Nullable String sourceMessageId) {
        final AiReplyMetadata classification = AiReplyMetadata.from(metadata.generationOutcome(), metadata.failureCategory());
        if (classification.degraded() && (escalationNotice || StringUtils.hasText(mediaUrl) || StringUtils.hasText(mediaType)))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "INVALID_DEGRADED_REPLY");
        if (expectedConversationId == null || expectedAiEpoch == null || expectedAiEpoch < 0
                || !StringUtils.hasText(sourceMessageId) || sourceMessageId.length() > 512
                || !sourceMessageId.equals(sourceMessageId.trim()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "INVALID_AI_SOURCE_BINDING");
        if (outboundTransaction == null || outboundJdbc == null || whatsAppPurchases == null)
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "WHATSAPP_REPLY_RESERVATION_UNAVAILABLE");
        String phone = normalizePhone(customerPhone);
        UUID conversationId = conversationRepository.findOwnedWhatsAppIdByPhone(sellerId, phone).orElse(null);
        if (!expectedConversationId.equals(conversationId)) return false;
        String customerReply = CustomerMessageSanitizer.forCustomer(reply);
        UUID intent = UUID.randomUUID();
        String messageId = "ai." + intent;
        Boolean reserved = outboundTransaction.execute(tx -> {
            if (currentWhatsAppReply(sellerId, conversationId, phone, expectedAiEpoch, sourceMessageId, escalationNotice) == null)
                return false;
            return outboundJdbc.update("""
                    INSERT INTO conversation_messages(seller_id,conversation_id,integration_id,provider_message_id,
                        role,content,occurred_at,delivery_status,source_message_id,ai_request_id,client_side_correlation_id,
                        ai_updated_at,generation_outcome,failure_category,channel,ai_epoch)
                    VALUES (?,?,NULL,?,'AI',?,NOW(),'SENDING',?,?,?,NOW(),?,?,'WHATSAPP',?)
                    ON CONFLICT (conversation_id,source_message_id) WHERE role='AI' AND source_message_id IS NOT NULL DO NOTHING
                    """, sellerId, conversationId, messageId, customerReply, sourceMessageId, intent, intent.toString(),
                    classification.generationOutcome(), classification.failureCategory(), expectedAiEpoch) == 1;
        });
        if (!Boolean.TRUE.equals(reserved)) return false;

        // The committed SENDING row is never reclaimed, including after a crash
        // or a provider acknowledgement whose final database commit is lost.
        WhatsAppDispatchResult result = outboundTransaction.execute(tx -> {
            boolean attempted = false;
            boolean accepted = false;
            try {
                Conversation current = currentWhatsAppReply(sellerId, conversationId, phone, expectedAiEpoch,
                        sourceMessageId, escalationNotice);
                if (current == null) {
                    finishWhatsAppReply(sellerId, conversationId, messageId, "FAILED", "NOT_ATTEMPTED");
                    return new WhatsAppDispatchResult(false, null);
                }
                if (classification.degraded()) log.info("event=AI_FALLBACK_SEND_STARTED channel=WHATSAPP conversation_id={} failure_category={}",
                        conversationId, classification.failureCategory());
                attempted = true;
                accepted = StringUtils.hasText(mediaUrl)
                        ? evolutionApiService.sendMediaMessage(sellerId, toRemoteJid(phone), mediaUrl.trim(), mediaType, customerReply)
                        : evolutionApiService.sendTextMessageOnce(sellerId, toRemoteJid(phone), customerReply);
                if (!accepted) {
                    finishWhatsAppReply(sellerId, conversationId, messageId, "FAILED", "OUTCOME_UNKNOWN");
                    fallbackSendFailed(conversationId, classification);
                    return new WhatsAppDispatchResult(false, null);
                }
                finishWhatsAppReply(sellerId, conversationId, messageId, "SENT", null);
                if (!classification.degraded()) whatsAppPurchases.summarySent(sellerId, conversationId, customerReply);
                if (classification.legacy()) recordAiReply(sellerId, phone, customerReply);
                else recordAiReply(sellerId, phone, customerReply, classification);
                return new WhatsAppDispatchResult(true, null);
            } catch (RuntimeException failure) {
                // Return the failure through the transaction so a proven result
                // can commit before it is propagated. A failed commit keeps SENDING.
                finishWhatsAppReply(sellerId, conversationId, messageId, accepted ? "SENT" : "FAILED",
                        accepted ? "ACCEPTED_HISTORY_FAILED" : attempted ? "OUTCOME_UNKNOWN" : "NOT_ATTEMPTED");
                if (!accepted) fallbackSendFailed(conversationId, classification);
                return new WhatsAppDispatchResult(false, accepted
                        ? new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "WHATSAPP_REPLY_ACCEPTED_HISTORY_FAILED", failure)
                        : failure);
            }
        });
        if (result == null) return false;
        if (result.failure() != null) throw result.failure();
        if (result.accepted()) {
            if (replyMetrics != null) replyMetrics.sent("WHATSAPP", classification);
            if (classification.degraded()) log.info("event=AI_FALLBACK_SEND_SUCCEEDED channel=WHATSAPP conversation_id={} failure_category={} result=PROVIDER_ACCEPTED",
                    conversationId, classification.failureCategory());
        }
        return result.accepted();
    }

    private Conversation currentWhatsAppReply(UUID sellerId, UUID conversationId, String phone, long epoch,
            String sourceMessageId, boolean escalationNotice) {
        Conversation conversation = conversationRepository.lockBySellerIdAndId(sellerId, conversationId).orElse(null);
        if (conversation == null || !"WHATSAPP".equals(conversation.getChannel())
                || !phone.equals(conversation.getCustomerPhone())) return null;
        String status = conversation.getStatus();
        if (!(MessageClassifier.AI_HANDLING.equals(status) || MessageClassifier.HOT_LEAD.equals(status)
                || escalationNotice && MessageClassifier.REQUIRES_ATTENTION.equals(status))) return null;
        if (epoch != whatsAppAiEpoch(sellerId, conversationId)
                || !whatsAppPurchases.replyCurrent(sellerId, conversationId, sourceMessageId)) return null;
        requireWhatsAppAvailable(sellerId);
        return conversation;
    }

    private void finishWhatsAppReply(UUID sellerId, UUID conversationId, String messageId, String status, String reason) {
        int changed = outboundJdbc.update("""
                UPDATE conversation_messages SET delivery_status=?,delivery_failure_reason=?,ai_updated_at=NOW()
                WHERE seller_id=? AND conversation_id=? AND provider_message_id=? AND channel='WHATSAPP'
                    AND delivery_status IN ('SENDING','SENT')
                """, status, reason, sellerId, conversationId, messageId);
        if (changed != 1) throw new IllegalStateException("WhatsApp outbound transition unavailable.");
    }

    private record WhatsAppDispatchResult(boolean accepted, RuntimeException failure) {}

    private void fallbackSendFailed(UUID conversationId, AiReplyMetadata metadata) {
        if (metadata.degraded()) log.info("event=AI_FALLBACK_SEND_FAILED channel=WHATSAPP conversation_id={} failure_category={}",
                conversationId, metadata.failureCategory());
        if (replyMetrics != null) replyMetrics.failed("WHATSAPP", metadata);
    }

    @Transactional
    public ConversationDTOs.ConversationSummary escalateToRequiresAttention(
            UUID sellerId,
            String customerPhone,
            @Nullable String reason
    ) {
        if (!StringUtils.hasText(customerPhone)) {
            throw new IllegalArgumentException("Customer phone is required.");
        }

        String phone = normalizePhone(customerPhone);
        Instant now = Instant.now();
        Conversation conversation = findOwnedWhatsAppConversationForMutation(sellerId, phone)
                .orElseGet(() -> {
                    ensureSellerExists(sellerId);
                    Conversation created = new Conversation();
                    created.setSellerId(sellerId);
                    created.setCustomerPhone(phone);
                    created.setPriorityScore(0);
                    return created;
                });

        if (MessageClassifier.HUMAN_TAKEN.equals(conversation.getStatus())
                || MessageClassifier.RESOLVED.equals(conversation.getStatus())) {
            return ConversationDTOs.ConversationSummary.fromEntity(conversation, 0);
        }

        if (!MessageClassifier.REQUIRES_ATTENTION.equals(conversation.getStatus())) {
            conversation.setPreviousStatus(conversation.getStatus());
        }
        conversation.setStatus(MessageClassifier.REQUIRES_ATTENTION);
        conversation.setPriorityScore(Math.max(
                safePriority(conversation.getPriorityScore()),
                MessageClassifier.priorityDelta(MessageClassifier.REQUIRES_ATTENTION)
        ));
        conversation.setLastMessage(TERMINAL_FAILURE_LAST_MESSAGE);
        conversation.setLastMessageRole("AI");
        conversation.setLastActivity(now);

        Conversation saved = persistConversation(conversation);
        publish(saved);
        log.warn("Conversation escalated to REQUIRES_ATTENTION sellerId={} phone={} reason={}",
                sellerId, phone, LogSanitizer.sanitize(reason));
        return ConversationDTOs.ConversationSummary.fromEntity(saved, 0);
    }

    @Transactional
    public ConversationDTOs.ConversationSummary recordMerchantReply(UUID sellerId, String customerPhone, String merchantReply) {
        if (!StringUtils.hasText(merchantReply)) {
            throw new IllegalArgumentException("Merchant reply must not be blank.");
        }

        String phone = normalizePhone(customerPhone);
        String trimmedReply = merchantReply.trim();
        Instant now = Instant.now();
        Conversation conversation = findOwnedWhatsAppConversationForMutation(sellerId, phone)
                .orElseGet(() -> {
                    ensureSellerExists(sellerId);
                    Conversation created = new Conversation();
                    created.setSellerId(sellerId);
                    created.setCustomerPhone(phone);
                    created.setPriorityScore(0);
                    created.setStatus(MessageClassifier.HUMAN_TAKEN);
                    created.setLastActivity(now);
                    return created;
                });

        if (isSameLastMessage(conversation, "HUMAN", trimmedReply)) {
            log.debug("Skipping duplicate merchant reply sellerId={} phone={}", sellerId, phone);
            return ConversationDTOs.ConversationSummary.fromEntity(conversation, 0);
        }

        String messageId = appendHistory(conversation.getSellerId(), phone, "HUMAN", trimmedReply, null, null, conversation.getId());
        conversation.setLastMessage(trimmedReply);
        conversation.setLastMessageRole("HUMAN");
        conversation.setLastMessageId(messageId);
        conversation.setStatus(MessageClassifier.HUMAN_TAKEN);
        conversation.setLastActivity(now);
        Conversation saved = persistConversation(conversation);
        cancelPendingAi(saved);
        publish(saved);
        return ConversationDTOs.ConversationSummary.fromEntity(saved, 0);
    }

    @Transactional
    public ConversationDTOs.ConversationSummary release(UUID sellerId, UUID conversationId) {
        Conversation conversation = findOwnedConversationForMutation(sellerId, conversationId);
        if (MessageClassifier.HUMAN_TAKEN.equals(conversation.getStatus())) {
            if (conversation.isInstagram()) {
                conversation.setStatus(MessageClassifier.HOT_LEAD.equals(conversation.getPreviousStatus())
                        ? MessageClassifier.HOT_LEAD : MessageClassifier.AI_HANDLING);
                conversation.setPreviousStatus(null);
                conversation.setLastActivity(Instant.now());
                Conversation saved = conversationRepository.save(conversation);
                publish(saved);
                return ConversationDTOs.ConversationSummary.fromEntity(saved, 0);
            }
            String previousStatus = conversation.getPreviousStatus();
            if (previousStatus == null) {
                previousStatus = redisTemplate.opsForValue().get(previousStatusKey(conversationId));
            }
            conversation.setStatus(resolveReleaseStatus(
                    previousStatus,
                    conversation.getLastMessageRole(),
                    conversation.getLastMessage()
            ));
            conversation.setPreviousStatus(null);
            conversation.setLastActivity(Instant.now());
            redisTemplate.delete(previousStatusKey(conversationId));
        }

        Conversation saved = conversationRepository.save(conversation);
        publish(saved);
        return ConversationDTOs.ConversationSummary.fromEntity(saved, 0);
    }

    @Transactional
    @CacheEvict(value = "dashboard", key = "#sellerId")
    public ConversationDTOs.ConversationSummary resolve(UUID sellerId, UUID conversationId) {
        Conversation conversation = findOwnedConversationForMutation(sellerId, conversationId);
        if (!MessageClassifier.RESOLVED.equals(conversation.getStatus())) {
            conversation.setPreviousStatus(null);
            conversation.setStatus(MessageClassifier.RESOLVED);
            conversation.setPriorityScore(0);
            conversation.setLastActivity(Instant.now());
        }

        cancelPendingAi(conversation);

        Conversation saved = conversationRepository.save(conversation);
        publish(saved);
        return ConversationDTOs.ConversationSummary.fromEntity(saved, 0);
    }

    @Transactional
    @CacheEvict(value = "dashboard", key = "#sellerId")
    public void reopenIfResolved(UUID sellerId, String customerPhone, String newStatus, String lastMessage, String messageId) {
        String phone = normalizePhone(customerPhone);
        conversationRepository.findBySellerIdAndCustomerPhone(sellerId, phone)
                .ifPresent(conversation -> {
                    if (MessageClassifier.RESOLVED.equals(conversation.getStatus())) {
                        String targetStatus = MessageClassifier.normalizeStatus(newStatus);
                        if (MessageClassifier.RESOLVED.equals(targetStatus) || MessageClassifier.HUMAN_TAKEN.equals(targetStatus)) {
                            targetStatus = MessageClassifier.AI_HANDLING;
                        }
                        conversation.setPreviousStatus(null);
                        conversation.setStatus(targetStatus);
                        conversation.setPriorityScore(MessageClassifier.priorityDelta(targetStatus));
                        if (StringUtils.hasText(lastMessage)) {
                            conversation.setLastMessage(lastMessage.trim());
                        }
                        conversation.setLastMessageRole("CUSTOMER");
                        if (StringUtils.hasText(messageId)) {
                            conversation.setLastMessageId(messageId);
                        }
                        conversation.setLastActivity(Instant.now());

                        Conversation saved = conversationRepository.save(conversation);
                        publish(saved);
                        log.info("Reopened resolved conversation id={} sellerId={} phone={} status={}",
                                saved.getId(), sellerId, phone, saved.getStatus());
                    }
                });
    }

    @Transactional
    public ConversationDTOs.ConversationSummary createCustomer(UUID sellerId, String name, String rawPhone) {
        if (!StringUtils.hasText(rawPhone)) {
            throw new IllegalArgumentException("Phone is required.");
        }

        String phone = normalizePhone(rawPhone.trim());
        if (phone.length() < 8 || phone.length() > 15) {
            throw new IllegalArgumentException("Phone must be 8-15 digits after normalization.");
        }

        Conversation conversation = conversationRepository
                .findBySellerIdAndCustomerPhone(sellerId, phone)
                .orElseGet(() -> {
                    ensureSellerExists(sellerId);
                    Conversation created = new Conversation();
                    created.setSellerId(sellerId);
                    created.setCustomerPhone(phone);
                    created.setPriorityScore(0);
                    created.setStatus(MessageClassifier.AI_HANDLING);
                    created.setLastActivity(Instant.now());
                    return created;
                });

        if (StringUtils.hasText(name)) {
            conversation.setCustomerName(truncate(name.trim(), 100));
        }

        Conversation saved = persistConversation(conversation);
        publish(saved);
        return ConversationDTOs.ConversationSummary.fromEntity(saved, 0);
    }

    @Transactional
    public ConversationDTOs.ConversationSummary upsert(
            UUID sellerId,
            String customerPhone,
            String customerName,
            String lastMessage,
            String lastMessageRole,
            String status,
            int priorityDelta,
            Boolean recordHistory
    ) {
        return upsert(sellerId, customerPhone, customerName, lastMessage, lastMessageRole, status, priorityDelta, recordHistory, null, null);
    }

    @Transactional
    public ConversationDTOs.ConversationSummary upsert(
            UUID sellerId,
            String customerPhone,
            String customerName,
            String lastMessage,
            String lastMessageRole,
            String status,
            int priorityDelta,
            Boolean recordHistory,
            String messageId,
            Instant createdAt
    ) {
        if (!StringUtils.hasText(customerPhone)) {
            throw new IllegalArgumentException("Customer phone is required.");
        }

        String phone = normalizePhone(customerPhone);
        String normalizedStatus = MessageClassifier.normalizeStatus(status);
        Instant now = Instant.now();
        Conversation conversation = findOwnedWhatsAppConversationForMutation(sellerId, phone)
                .orElseGet(() -> {
                    ensureSellerExists(sellerId);
                    Conversation created = new Conversation();
                    created.setSellerId(sellerId);
                    created.setCustomerPhone(phone);
                    created.setPriorityScore(0);
                    created.setStatus(MessageClassifier.AI_HANDLING);
                    return created;
                });

        boolean freshCustomerMessage = "CUSTOMER".equalsIgnoreCase(lastMessageRole)
                && StringUtils.hasText(lastMessage)
                && ((!Boolean.FALSE.equals(recordHistory)) || (StringUtils.hasText(messageId)
                        && !messageId.equals(conversation.getLastMessageId())
                        && (createdAt == null || conversation.getLastActivity() == null
                                || createdAt.isAfter(conversation.getLastActivity()))));
        if (!freshCustomerMessage && (MessageClassifier.HUMAN_TAKEN.equals(conversation.getStatus())
                || MessageClassifier.RESOLVED.equals(conversation.getStatus()))) {
            return ConversationDTOs.ConversationSummary.fromEntity(conversation, 0);
        }

        if (StringUtils.hasText(customerName)) {
            conversation.setCustomerName(truncate(customerName.trim(), 100));
        }
        if (StringUtils.hasText(lastMessage)) {
            conversation.setLastMessage(lastMessage.trim());
        }
        if (StringUtils.hasText(lastMessageRole)) {
            conversation.setLastMessageRole(lastMessageRole.trim().toUpperCase());
        }

        if (StringUtils.hasText(lastMessage) && StringUtils.hasText(lastMessageRole)) {
            if (!Boolean.FALSE.equals(recordHistory)) {
                String msgId = appendHistory(
                        conversation.getSellerId(),
                        phone,
                        lastMessageRole.trim().toUpperCase(),
                        lastMessage.trim(),
                        messageId,
                        createdAt,
                        conversation.getId()
                );
                conversation.setLastMessageId(msgId);
            } else if (StringUtils.hasText(messageId)) {
                conversation.setLastMessageId(messageId);
            }
        }

        if (!MessageClassifier.HUMAN_TAKEN.equals(conversation.getStatus())) {
            if (MessageClassifier.REQUIRES_ATTENTION.equals(conversation.getStatus())) {
                // Keep REQUIRES_ATTENTION unless explicitly handled
            } else if (MessageClassifier.HOT_LEAD.equals(conversation.getStatus())) {
                if (MessageClassifier.REQUIRES_ATTENTION.equals(normalizedStatus)) {
                    conversation.setStatus(MessageClassifier.REQUIRES_ATTENTION);
                }
                // Monotonic transition: prevent downgrading HOT_LEAD to AI_HANDLING
            } else {
                conversation.setStatus(normalizedStatus);
            }
        }
        conversation.setPriorityScore(Math.max(0, safePriority(conversation.getPriorityScore()) + priorityDelta));
        conversation.setLastActivity(now);

        Conversation saved = persistConversation(conversation);
        publish(saved);
        return ConversationDTOs.ConversationSummary.fromEntity(saved, 0);
    }

    @Scheduled(fixedRateString = "${smarttijara.conversation.auto-release-interval-ms:60000}")
    public void autoReleaseStuckConversations() {
        Instant cutoff = Instant.now().minus(autoReleaseMinutes, ChronoUnit.MINUTES);
        List<Conversation> stuck = conversationRepository.findStuckHumanTakenConversations(cutoff);
        if (stuck.isEmpty()) {
            return;
        }

        log.info("Auto-releasing {} stuck HUMAN_TAKEN conversations (cutoff={})", stuck.size(), cutoff);
        Set<UUID> sellerIds = new HashSet<>();
        for (Conversation conversation : stuck) {
            if (conversation.getSellerId() != null) {
                sellerIds.add(conversation.getSellerId());
            }
        }
        Map<UUID, Seller> sellersById = new HashMap<>();
        if (!sellerIds.isEmpty() && sellerRepository != null) {
            for (Seller seller : sellerRepository.findAllById(sellerIds)) {
                sellersById.put(seller.getId(), seller);
            }
        }

        for (Conversation conversation : stuck) {
            try {
                if (conversation.getSellerId() != null) {
                    Seller seller = sellersById.get(conversation.getSellerId());
                    if (seller != null) {
                        boolean channelAiEnabled = conversation.isInstagram()
                                ? seller.isInstagramAiEnabled()
                                : seller.isWhatsappAiEnabled();
                        if (!channelAiEnabled) {
                            continue;
                        }
                    }
                }
                String previousStatus = conversation.getPreviousStatus();
                String restoredStatus = conversation.isInstagram()
                        ? (MessageClassifier.HOT_LEAD.equals(previousStatus) ? MessageClassifier.HOT_LEAD : MessageClassifier.AI_HANDLING)
                        : (previousStatus != null ? previousStatus : MessageClassifier.AI_HANDLING);
                conversation.setStatus(restoredStatus);
                conversation.setPreviousStatus(null);
                conversation.setLastActivity(Instant.now());
                conversationRepository.save(conversation);
                publish(conversation);
                if (conversation.isInstagram()) {
                    log.info("event=CONVERSATION_AI_AUTO_RESUMED channel=INSTAGRAM conversation_id={} seller_id={} reason=TAKEOVER_TIMEOUT_EXPIRED",
                            conversation.getId(), conversation.getSellerId());
                }
                log.info("Auto-released conversation id={} sellerId={} restoredStatus={}",
                        conversation.getId(), conversation.getSellerId(), conversation.getStatus());
            } catch (Exception exception) {
                log.warn("Failed to auto-release conversation id={} error={}",
                        conversation.getId(), exception.getMessage());
            }
        }
    }

    private boolean isInstagramAiEnabled(UUID sellerId) {
        if (sellerId == null) return false;
        try {
            return sellerRepository.findById(sellerId)
                    .map(Seller::isInstagramAiEnabled)
                    .orElse(true);
        } catch (Exception ex) {
            return true;
        }
    }

    private Conversation findOwnedConversation(UUID sellerId, UUID conversationId) {
        return conversationRepository.findBySellerIdAndId(sellerId, conversationId)
                .orElseThrow(() -> new IllegalArgumentException("Conversation not found."));
    }

    private Conversation findOwnedConversationForMutation(UUID sellerId, UUID conversationId) {
        return conversationRepository.lockBySellerIdAndId(sellerId, conversationId)
                .orElseThrow(() -> new IllegalArgumentException("Conversation not found."));
    }

    public static String whatsAppAiEpochKey(UUID sellerId, UUID conversationId) {
        return "chat:epoch:" + sellerId + ":WHATSAPP:" + conversationId;
    }

    /** Captured while the owned conversation row lock is held by ingress/send; Redis failures fail closed. */
    public long whatsAppAiEpoch(UUID sellerId, UUID conversationId) {
        String value = redisTemplate.opsForValue().get(whatsAppAiEpochKey(sellerId, conversationId));
        if (value == null) return 0;
        try {
            long epoch = Long.parseLong(value);
            if (epoch >= 0) return epoch;
        } catch (NumberFormatException ignored) { }
        throw new IllegalStateException("WhatsApp AI epoch unavailable.");
    }

    private void cancelPendingAi(Conversation conversation) {
        if (conversation.isInstagram()) {
            if (aiTurns != null) aiTurns.cancelPending(conversation.getSellerId(), conversation.getId());
            return;
        }
        String lane = conversation.getSellerId() + ":WHATSAPP:" + conversation.getId();
        Long epoch = redisTemplate.execute(CANCEL_WHATSAPP_BATCH_SCRIPT, List.of(
                whatsAppAiEpochKey(conversation.getSellerId(), conversation.getId()),
                "buffer:" + lane, "timer:" + lane, "smarttijara:active_buffers"));
        if (epoch == null) throw new IllegalStateException("WhatsApp AI cancellation unavailable.");
    }

    private java.util.Optional<Conversation> findOwnedWhatsAppConversationForMutation(UUID sellerId, String phone) {
        return conversationRepository.findOwnedWhatsAppIdByPhone(sellerId, phone)
                .flatMap(id -> conversationRepository.lockBySellerIdAndId(sellerId, id));
    }

    public void requireWhatsAppAvailable(UUID sellerId) {
        if (!sellerRepository.findById(sellerId)
                .map(seller -> seller.getWhatsAppStatus() == AuthDTOs.WhatsAppProvisioningStatus.READY)
                .orElse(false)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "WHATSAPP_UNAVAILABLE");
        }
    }

    private HistoryPage readHistory(UUID sellerId, String customerPhone, String before, int requestedLimit) {
        int limit = requestedLimit > 0 ? Math.min(requestedLimit, MAX_HISTORY_LIMIT) : DEFAULT_HISTORY_LIMIT;
        String phone = normalizePhone(customerPhone);
        String key = historyKey(sellerId, phone);
        Long size = redisTemplate.opsForList().size(key);
        long total = size != null ? size : 0L;
        if (total == 0L) {
            return new HistoryPage(List.of(), null);
        }

        long endExclusive = parseCursor(before, total);
        long start = Math.max(0L, endExclusive - limit);
        long end = endExclusive - 1L;
        if (end < start) {
            return new HistoryPage(List.of(), null);
        }

        List<String> rawEntries = redisTemplate.opsForList().range(key, start, end);
        List<ConversationDTOs.ChatMessage> messages = new ArrayList<>();
        Set<String> seenMessageIds = new HashSet<>();
        if (rawEntries != null) {
            for (String rawEntry : rawEntries) {
                toChatMessage(rawEntry).ifPresent(message -> {
                    if (!isRecentDuplicate(seenMessageIds, message)) {
                        messages.add(message);
                    }
                });
            }
        }

        String nextCursor = start > 0L ? Long.toString(start) : null;
        return new HistoryPage(messages, nextCursor);
    }

    private HistoryPage readProviderHistory(Conversation conversation, String before, int requestedLimit) {
        requireInstagramSupport();
        int limit = requestedLimit > 0 ? Math.min(requestedLimit, MAX_HISTORY_LIMIT) : DEFAULT_HISTORY_LIMIT;
        long beforeId = parseCursor(before, Long.MAX_VALUE);
        List<ConversationMessage> rows = providerMessages.history(conversation.getSellerId(),
                conversation.getId(), beforeId, PageRequest.of(0, limit + 1));
        boolean hasMore = rows.size() > limit;
        List<ConversationMessage> page = rows.subList(0, Math.min(rows.size(), limit));
        String nextCursor = hasMore ? Long.toString(page.get(page.size() - 1).getId()) : null;
        List<ConversationDTOs.ChatMessage> messages = new ArrayList<>(page.stream()
                .map(message -> media == null ? message.toChatMessage()
                        : media.enrich(conversation.getSellerId(), conversation.getId(), message.toChatMessage())).toList());
        Collections.reverse(messages);
        return new HistoryPage(messages, nextCursor);
    }

    private java.util.Optional<ConversationDTOs.ChatMessage> toChatMessage(String rawEntry) {
        if (!StringUtils.hasText(rawEntry)) {
            return java.util.Optional.empty();
        }

        try {
            JsonNode node = objectMapper.readTree(rawEntry);
            String content = node.path("content").asText("");
            if (!StringUtils.hasText(content)) {
                return java.util.Optional.empty();
            }
            String rawRole = node.path("role").asText("");
            String id = firstText(node, "messageId", "id");
            if (!StringUtils.hasText(id)) {
                id = UUID.randomUUID().toString();
            }
            String role = normalizeRole(rawRole);
            Instant createdAt = parseInstant(node.path("createdAt").asText(null));
            AiReplyMetadata metadata = AiReplyMetadata.from(node.path("generationOutcome").asText(null),
                    node.path("failureCategory").asText(null));
            return java.util.Optional.of(new ConversationDTOs.ChatMessage(id, role, content, createdAt, null,
                    null, metadata.generationOutcome(), metadata.failureCategory()));
        } catch (Exception exception) {
            return java.util.Optional.of(new ConversationDTOs.ChatMessage(UUID.randomUUID().toString(), "AI", rawEntry, null, null));
        }
    }

    public String appendHistory(UUID sellerId, String customerPhone, String role, String content, String messageId, Instant createdAt) {
        return appendHistory(sellerId, customerPhone, role, content, messageId, createdAt, null, null);
    }

    String appendHistory(
            UUID sellerId,
            String customerPhone,
            String role,
            String content,
            String messageId,
            Instant createdAt,
            @Nullable UUID conversationId
    ) {
        return appendHistory(sellerId, customerPhone, role, content, messageId, createdAt, conversationId, null);
    }

    String appendHistory(
            UUID sellerId,
            String customerPhone,
            String role,
            String content,
            String messageId,
            Instant createdAt,
            @Nullable UUID conversationId,
            String clientSideCorrelationId
    ) {
        return appendHistory(sellerId, customerPhone, role, content, messageId, createdAt, conversationId,
                clientSideCorrelationId, AiReplyMetadata.LEGACY);
    }

    String appendHistory(UUID sellerId, String customerPhone, String role, String content, String messageId,
            Instant createdAt, @Nullable UUID conversationId, String clientSideCorrelationId, AiReplyMetadata metadata) {
        String phone = normalizePhone(customerPhone);
        String id = StringUtils.hasText(messageId) ? messageId.trim() : UUID.randomUUID().toString();
        String normalizedRole = normalizeRole(role);
        Instant created = createdAt != null ? createdAt : Instant.now();
        String historyKey = historyKey(sellerId, phone);
        String messageIdKey = historyMessageIdKey(sellerId, phone, id);
        boolean appended;
        try {
            Map<String, Object> history = new HashMap<>(Map.of(
                    "id", id,
                    "messageId", id,
                    "role", normalizedRole,
                    "content", content,
                    "createdAt", created.toString()
            ));
            if (!metadata.legacy()) history.put("generationOutcome", metadata.generationOutcome());
            if (metadata.failureCategory() != null) history.put("failureCategory", metadata.failureCategory());
            String payload = objectMapper.writeValueAsString(history);
            Long result = redisTemplate.execute(
                    APPEND_HISTORY_SCRIPT,
                    List.of(messageIdKey, historyKey),
                    Long.toString(IDEMPOTENCY_KEY_TTL.toMillis()),
                    Long.toString(HISTORY_LIST_TTL.toMillis()),
                    payload
            );
            appended = Long.valueOf(1L).equals(result);
        } catch (Exception exception) {
            log.warn("Could not append conversation history sellerId={} phone={} error={}",
                    sellerId, phone, exception.getMessage());
            return id;
        }

        if (!appended) {
            log.debug("Skipping duplicate conversation message sellerId={} phone={} messageId={}",
                    sellerId, phone, id);
            return id;
        }

        RealtimeDiagnostics.mark("history_persisted_at", sellerId, id);

        publishMessage(sellerId, phone, conversationId, id, normalizedRole, content, created, clientSideCorrelationId,
                null, metadata);
        return id;
    }

    private void publishMessage(
            UUID sellerId,
            String phone,
            @Nullable UUID conversationId,
            String id,
            String role,
            String content,
            Instant createdAt,
            String clientSideCorrelationId
    ) {
        runAfterCommit(() -> doPublishMessage(sellerId, phone, conversationId, id, role, content, createdAt, clientSideCorrelationId));
    }

    private void publishMessage(UUID sellerId, String phone, UUID conversationId, String id,
            String role, String content, Instant createdAt, String correlationId, String deliveryStatus) {
        publishMessage(sellerId, phone, conversationId, id, role, content, createdAt, correlationId, deliveryStatus,
                AiReplyMetadata.LEGACY);
    }

    private void publishMessage(UUID sellerId, String phone, UUID conversationId, String id,
            String role, String content, Instant createdAt, String correlationId, String deliveryStatus,
            AiReplyMetadata metadata) {
        publishMessage(sellerId, phone, conversationId, id, role, content, createdAt, correlationId, deliveryStatus, metadata, null);
    }

    private void publishMessage(UUID sellerId, String phone, UUID conversationId, String id,
            String role, String content, Instant createdAt, String correlationId, String deliveryStatus,
            AiReplyMetadata metadata, InstagramSourceMetadata sourceMetadata) {
        if (conversationId == null && metadata.legacy()) {
            publishMessage(sellerId, phone, null, id, role, content, createdAt, correlationId);
            return;
        }
        runAfterCommit(() -> doPublishMessageForConversation(sellerId, phone, conversationId, id,
                role, content, createdAt, correlationId, deliveryStatus, metadata, sourceMetadata));
    }

    private void doPublishMessage(
            UUID sellerId,
            String phone,
            @Nullable UUID conversationId,
            String id,
            String role,
            String content,
            Instant createdAt,
            String clientSideCorrelationId
    ) {
        try {
            if (conversationId != null) {
                doPublishMessageForConversation(sellerId, phone, conversationId, id, role, content, createdAt, clientSideCorrelationId);
                return;
            }

            conversationRepository.findBySellerIdAndCustomerPhone(sellerId, phone)
                    .map(Conversation::getId)
                    .ifPresent(foundConversationId ->
                            doPublishMessageForConversation(sellerId, phone, foundConversationId, id, role, content, createdAt, clientSideCorrelationId));
        } catch (Exception e) {
            log.warn("Failed to resolve conversation for publish message event sellerId={} phone={} error={}", sellerId, phone, e.getMessage());
        }
    }

    private void doPublishMessageForConversation(
            UUID sellerId,
            String phone,
            UUID conversationId,
            String id,
            String role,
            String content,
            Instant createdAt,
            String clientSideCorrelationId
    ) {
        doPublishMessageForConversation(sellerId, phone, conversationId, id, role, content,
                createdAt, clientSideCorrelationId, null);
    }

    private void doPublishMessageForConversation(UUID sellerId, String phone, UUID conversationId,
            String id, String role, String content, Instant createdAt, String clientSideCorrelationId,
            String deliveryStatus) {
        doPublishMessageForConversation(sellerId, phone, conversationId, id, role, content, createdAt,
                clientSideCorrelationId, deliveryStatus, AiReplyMetadata.LEGACY);
    }

    private void doPublishMessageForConversation(UUID sellerId, String phone, UUID conversationId,
            String id, String role, String content, Instant createdAt, String clientSideCorrelationId,
            String deliveryStatus, AiReplyMetadata metadata) {
        doPublishMessageForConversation(sellerId, phone, conversationId, id, role, content, createdAt,
                clientSideCorrelationId, deliveryStatus, metadata, null);
    }

    private void doPublishMessageForConversation(UUID sellerId, String phone, UUID conversationId,
            String id, String role, String content, Instant createdAt, String clientSideCorrelationId,
            String deliveryStatus, AiReplyMetadata metadata, InstagramSourceMetadata sourceMetadata) {
        try {
            RealtimeDiagnostics.mark("persisted_at", sellerId, id);
            var message = new ConversationDTOs.ChatMessage(id, normalizeRole(role), content, createdAt,
                    clientSideCorrelationId, deliveryStatus, metadata.generationOutcome(), metadata.failureCategory(),
                    sourceMetadata == null ? null : sourceMetadata.kind().name(),
                    sourceMetadata == null ? null : sourceMetadata.subtype().name(),
                    sourceMetadata == null ? null : sourceMetadata.attachmentCount());
            Map<String, Object> messagePayload = Map.of(
                    "conversationId", conversationId,
                    "message", phone == null ? enrichProviderMedia(sellerId, conversationId, message) : message
            );
            String json = objectMapper.writeValueAsString(messagePayload);
            Map<String, String> event = new HashMap<>();
            event.put("event", "message");
            event.put("data", json);
            event.put("payload", json);

            String streamKey = STREAM_KEY_PREFIX + sellerId;
            RecordId recordId = redisTemplate.opsForStream().add(streamKey, event);
            try {
                redisTemplate.opsForStream().trim(streamKey, 1_000L, true);
            } catch (Exception exception) {
                log.warn("Could not trim inbox stream messageId={} streamKey={} error={}",
                        id, streamKey, exception.getMessage());
            }
            RealtimeDiagnostics.mark("event_published_at", sellerId, id);
            Map<String, String> pubSubEvent = new HashMap<>(event);
            if (recordId != null) pubSubEvent.put("id", recordId.getValue());
            redisTemplate.convertAndSend(PUB_CHANNEL_PREFIX + sellerId, objectMapper.writeValueAsString(pubSubEvent));
            if (deliveryStatus != null) {
                log.info("INSTAGRAM_REALTIME_PUBLISHED request_id={} timestamp={} result=PUBLISHED",
                        clientSideCorrelationId, Instant.now());
            }
        } catch (Exception e) {
            if (deliveryStatus != null) {
                log.warn("INSTAGRAM_REALTIME_PUBLISHED request_id={} timestamp={} result=FAILED",
                        clientSideCorrelationId, Instant.now());
            } else {
                log.warn("Failed to publish message event for sellerId={} phone={}", sellerId, phone, e);
            }
        }
    }

    private ConversationDTOs.ChatMessage enrichProviderMedia(UUID sellerId, UUID conversationId, ConversationDTOs.ChatMessage message) {
        return media == null ? message : media.enrich(sellerId, conversationId, message);
    }

    public void publishProviderMediaUpdate(UUID sellerId, UUID conversationId, String providerMessageId) {
        if (media == null) return;
        providerMessages.findBySellerIdAndConversationIdAndProviderMessageId(sellerId, conversationId, providerMessageId)
                .ifPresent(message -> {
                    var metadata = message.getSourceKind() == null ? null : InstagramSourceMetadata.fromStored(
                            message.getSourceKind(), message.getSourceSubtype(), message.getAttachmentCount(), message.getContent());
                    runAfterCommit(() -> doPublishMessageForConversation(sellerId, null, conversationId, providerMessageId,
                            message.getRole(), message.getContent(), message.getOccurredAt(), message.getClientSideCorrelationId(),
                            message.getDeliveryStatus(), AiReplyMetadata.from(message.getGenerationOutcome(), message.getFailureCategory()), metadata));
                });
    }

    private String appendHistory(UUID sellerId, String customerPhone, String role, String content) {
        return appendHistory(sellerId, customerPhone, role, content, null, null);
    }

    private static boolean isSameLastMessage(Conversation conversation, String role, String content) {
        return StringUtils.hasText(content)
                && StringUtils.hasText(conversation.getLastMessage())
                && StringUtils.hasText(conversation.getLastMessageRole())
                && role.equalsIgnoreCase(conversation.getLastMessageRole().trim())
                && content.trim().equals(conversation.getLastMessage().trim());
    }

    private static boolean isRecentDuplicate(
            Set<String> seenMessageIds,
            ConversationDTOs.ChatMessage candidate
    ) {
        String messageId = normalizeMessageId(candidate.id());
        if (!StringUtils.hasText(messageId)) {
            return false;
        }
        return !seenMessageIds.add(messageId);
    }

    private static String normalizeMessageId(String messageId) {
        return StringUtils.hasText(messageId) ? messageId.trim() : null;
    }

    private static String firstText(JsonNode node, String... fieldNames) {
        for (String fieldName : fieldNames) {
            String value = node.path(fieldName).asText(null);
            if (StringUtils.hasText(value)) {
                return value.trim();
            }
        }
        return null;
    }

    private static String normalizeMessageContent(String content) {
        return content == null ? "" : content.strip().replaceAll("\\s+", " ");
    }

    private void publish(Conversation conversation) {
        runAfterCommit(() -> doPublish(conversation));
    }

    private void runAfterCommit(Runnable publisher) {
        if (TransactionSynchronizationManager.isActualTransactionActive()
                && TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    publisher.run();
                }
            });
        } else {
            publisher.run();
        }
    }

    private void doPublish(Conversation conversation) {
        RealtimeDiagnostics.mark("conversation_committed_at", conversation.getSellerId(), conversation.getLastMessageId());
        invalidateDashboardOverviewCache(conversation.getSellerId());

        String streamKey = STREAM_KEY_PREFIX + conversation.getSellerId();
        RecordId recordId;
        try {
            ConversationDTOs.ConversationSummary summary = ConversationDTOs.ConversationSummary.fromEntity(conversation, 0);
            String summaryJson = objectMapper.writeValueAsString(summary);
            Map<String, String> event = new HashMap<>();
            event.put("event", "conversation");
            event.put("data", summaryJson);
            event.put("type", "conversation.updated");
            event.put("payload", summaryJson);
            recordId = redisTemplate.opsForStream().add(streamKey, event);
            try {
                redisTemplate.opsForStream().trim(streamKey, 1_000L, true);
            } catch (Exception exception) {
                log.warn("Could not trim inbox stream conversationId={} streamKey={} error={}",
                        conversation.getId(), streamKey, exception.getMessage());
            }
            String id = recordId != null ? recordId.getValue() : "";
            if (recordId == null) {
                log.warn("Redis Stream returned null RecordId for conversationId={} streamKey={}",
                        conversation.getId(), streamKey);
                return;
            }
            log.info("Successfully published conversationId={} (status={}, lastMessageRole={}) to inbox stream",
                    conversation.getId(), conversation.getStatus(), conversation.getLastMessageRole());

            Map<String, String> pubSubEvent = new HashMap<>(event);
            pubSubEvent.put("id", id);
            try {
                RealtimeDiagnostics.mark("summary_published_at", conversation.getSellerId(), conversation.getLastMessageId());
                redisTemplate.convertAndSend(PUB_CHANNEL_PREFIX + conversation.getSellerId(),
                        objectMapper.writeValueAsString(pubSubEvent));
            } catch (Exception exception) {
                log.warn("Could not publish inbox Pub/Sub event conversationId={} error={}",
                        conversation.getId(), exception.getMessage());
            }
        } catch (Exception exception) {
            log.error("Could not publish inbox stream event conversationId={} error={}",
                    conversation.getId(), exception.getMessage(), exception);
        }
    }

    private void invalidateDashboardOverviewCache(UUID sellerId) {
        try {
            redisTemplate.delete(DASHBOARD_OVERVIEW_CACHE_KEY_PREFIX + sellerId);
        } catch (Exception exception) {
            log.warn("Could not invalidate dashboard overview cache sellerId={} error={}",
                    sellerId, exception.getMessage());
        }
    }

    private static long parseCursor(String before, long total) {
        if (!StringUtils.hasText(before)) {
            return total;
        }
        try {
            long parsed = Long.parseLong(before);
            return Math.max(0L, Math.min(parsed, total));
        } catch (NumberFormatException exception) {
            return total;
        }
    }

    private static Instant parseInstant(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        try {
            return Instant.parse(value);
        } catch (Exception exception) {
            return null;
        }
    }

    private static String normalizeRole(String role) {
        if (!StringUtils.hasText(role)) {
            return "AI";
        }
        return switch (role.trim().toLowerCase()) {
            case "user", "customer" -> "CUSTOMER";
            case "human", "merchant", "seller" -> "HUMAN";
            default -> "AI";
        };
    }

    static String resolveReleaseStatus(String previousStatus, String lastMessageRole, String lastMessage) {
        if ("HUMAN".equalsIgnoreCase(StringUtils.trimWhitespace(lastMessageRole))
                || MessageClassifier.REQUIRES_ATTENTION.equalsIgnoreCase(StringUtils.trimWhitespace(previousStatus))) {
            return MessageClassifier.AI_HANDLING;
        }
        if (!MessageClassifier.isKnownStatus(previousStatus) || MessageClassifier.HUMAN_TAKEN.equals(previousStatus)) {
            return MessageClassifier.classify(lastMessage);
        }
        return MessageClassifier.normalizeStatus(previousStatus);
    }

    private static String historyKey(UUID sellerId, String customerPhone) {
        return "session:" + secureSessionKey(sellerId, customerPhone);
    }

    private static String historyMessageIdKey(UUID sellerId, String customerPhone, String messageId) {
        return "smarttijara:conversation:history-message:"
                + secureSessionKey(sellerId, customerPhone)
                + ":"
                + sha256Hex(messageId);
    }

    private static String secureSessionKey(UUID sellerId, String customerPhone) {
        return sha256Hex(sellerId + "||" + customerPhone);
    }

    private static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is not available.", exception);
        }
    }

    private static String toRemoteJid(String customerPhone) {
        return customerPhone.contains("@") ? customerPhone : customerPhone + "@s.whatsapp.net";
    }

    private static int safePriority(Integer priorityScore) {
        return priorityScore != null ? priorityScore : 0;
    }

    private static String normalizePhone(String rawPhone) {
        return PhoneNormalizer.normalizeMoroccan(rawPhone);
    }

    private static final String SELLER_PHONE_UNIQUE_CONSTRAINT = "uq_conversations_seller_customer_phone";

    /**
     * Persists a conversation and, on concurrent insert for the same seller + phone,
     * loads the existing row and applies the pending state (UPDATE instead of duplicate INSERT).
     */
    private Conversation persistConversation(Conversation conversation) {
        // FK guard: prevent INSERT with non-existent seller_id (e.g., after abandoned account cleanup).
        // New conversations have no ID yet; existing ones already passed FK validation on their original INSERT.
        if (conversation.getId() == null) {
            ensureSellerExists(conversation.getSellerId());
        }
        try {
            return conversationRepository.save(conversation);
        } catch (DataIntegrityViolationException exception) {
            if (!isSellerCustomerPhoneConflict(exception)) {
                throw exception;
            }
            log.warn("Concurrent insert for sellerId={} phone={}, merging into existing conversation",
                    conversation.getSellerId(), conversation.getCustomerPhone());
            return conversationRepository
                    .findBySellerIdAndCustomerPhone(conversation.getSellerId(), conversation.getCustomerPhone())
                    .map(existing -> {
                        copyConversationState(conversation, existing);
                        return conversationRepository.save(existing);
                    })
                    .orElseThrow(() -> exception);
        }
    }

    private static boolean isSellerCustomerPhoneConflict(DataIntegrityViolationException exception) {
        Throwable cause = exception.getMostSpecificCause();
        if (cause instanceof ConstraintViolationException constraintViolation) {
            String constraintName = constraintViolation.getConstraintName();
            return constraintName != null && constraintName.contains(SELLER_PHONE_UNIQUE_CONSTRAINT);
        }
        String message = exception.getMessage();
        return message != null && message.contains(SELLER_PHONE_UNIQUE_CONSTRAINT);
    }

    private void ensureSellerExists(UUID sellerId) {
        if (!sellerRepository.existsById(sellerId)) {
            log.warn("Cannot create conversation: seller was deleted (likely by abandoned account cleanup) sellerId={}", sellerId);
            throw new SellerDeletedException(sellerId);
        }
    }

    private static void copyConversationState(Conversation source, Conversation target) {
        if (source.getCustomerName() != null) {
            target.setCustomerName(source.getCustomerName());
        }
        if (source.getLastMessage() != null) {
            target.setLastMessage(source.getLastMessage());
        }
        if (source.getLastMessageRole() != null) {
            target.setLastMessageRole(source.getLastMessageRole());
        }
        if (source.getLastMessageId() != null) {
            target.setLastMessageId(source.getLastMessageId());
        }
        if (source.getStatus() != null) {
            target.setStatus(source.getStatus());
        }
        if (source.getPriorityScore() != null) {
            target.setPriorityScore(source.getPriorityScore());
        }
        if (source.getLastActivity() != null) {
            target.setLastActivity(source.getLastActivity());
        }
        if (source.getPreviousStatus() != null) {
            target.setPreviousStatus(source.getPreviousStatus());
        }
    }

    @Transactional(readOnly = true)
    public Page<ConversationDTOs.ConversationSummary> listCustomers(UUID sellerId, int page, int size) {
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), 100);
        PageRequest pageable = PageRequest.of(safePage, safeSize);
        Page<Conversation> conversations = conversationRepository.findBySellerIdOrderByLastActivityDesc(sellerId, pageable);
        return conversations.map(c -> ConversationDTOs.ConversationSummary.fromEntity(c, 0));
    }

    @Transactional(readOnly = true)
    public ConversationDTOs.ConversationSummary getCustomer(UUID sellerId, UUID customerId) {
        Conversation conversation = conversationRepository.findBySellerIdAndId(sellerId, customerId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Customer not found."));
        return ConversationDTOs.ConversationSummary.fromEntity(conversation, 0);
    }

    @Transactional
    public ConversationDTOs.ConversationSummary updateCustomer(UUID sellerId, UUID id, String name, String rawPhone) {
        Conversation conversation = conversationRepository.findBySellerIdAndId(sellerId, id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Customer not found."));

        if (conversation.isInstagram() && rawPhone != null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "INSTAGRAM_PHONE_EDIT_UNSUPPORTED");
        }

        if (name != null) {
            conversation.setCustomerName(StringUtils.hasText(name) ? truncate(name.trim(), 100) : null);
        }

        if (rawPhone != null) {
            if (!StringUtils.hasText(rawPhone)) {
                throw new IllegalArgumentException("Phone must not be empty.");
            }
            String phone = normalizePhone(rawPhone.trim());
            if (phone.length() < 8 || phone.length() > 15) {
                throw new IllegalArgumentException("Phone must be 8-15 digits after normalization.");
            }
            java.util.Optional<Conversation> existing = conversationRepository.findBySellerIdAndCustomerPhone(sellerId, phone);
            if (existing.isPresent() && !existing.get().getId().equals(id)) {
                throw new IllegalArgumentException("Phone number already in use by another customer.");
            }
            conversation.setCustomerPhone(phone);
        }

        conversation.setLastActivity(Instant.now());
        Conversation saved = conversationRepository.save(conversation);
        publish(saved);
        return ConversationDTOs.ConversationSummary.fromEntity(saved, 0);
    }

    @Transactional
    public void deleteConversation(UUID sellerId, UUID conversationId) {
        Conversation conversation = conversationRepository.findBySellerIdAndId(sellerId, conversationId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Conversation not found."));

        String avatarPublicId = conversation.getCustomerAvatarPublicId();

        // 1. Detach any confirmed orders referencing conversationId so all store statistics remain 100% preserved
        conversationRepository.detachOrdersFromConversation(conversationId);

        // 2. Delete conversation entity (cascades to conversation_messages, attachments, and queued deletions)
        conversationRepository.delete(conversation);

        // 3. Clear channel-specific Redis state
        if (!conversation.isInstagram()) {
            String phone = normalizePhone(conversation.getCustomerPhone());
            redisTemplate.delete(historyKey(sellerId, phone));
            redisTemplate.delete("livechat:buffer:" + sellerId + ":" + phone);
            redisTemplate.delete("livechat:timer:" + sellerId + ":" + phone);
            redisTemplate.delete("livechat:lock:" + sellerId + ":" + phone);
        }
        redisTemplate.delete(previousStatusKey(conversationId));

        // 4. Invalidate overview cache after commit
        runAfterCommit(() -> invalidateDashboardOverviewCache(sellerId));

        // 5. Asynchronously clean up Cloudinary avatar if present
        if (org.springframework.util.StringUtils.hasText(avatarPublicId) && instagramCustomerProfileService != null) {
            instagramCustomerProfileService.deleteAvatarAsync(avatarPublicId);
        }
    }

    @Transactional
    public void deleteCustomer(UUID sellerId, UUID id) {
        deleteConversation(sellerId, id);
    }

    private static String truncate(String value, int maxLength) {
        if (value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength);
    }

    private static String previousStatusKey(UUID conversationId) {
        return PREVIOUS_STATUS_KEY_PREFIX + conversationId;
    }

    private record HistoryPage(List<ConversationDTOs.ChatMessage> messages, String nextCursor) {
    }
}
