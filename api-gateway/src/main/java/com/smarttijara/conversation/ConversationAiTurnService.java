package com.smarttijara.conversation;

import com.smarttijara.common.CustomerMessageSanitizer;
import com.smarttijara.instagram.InstagramProperties;
import com.smarttijara.instagram.InstagramSourceMetadata;
import com.smarttijara.instagram.InstagramMessageAttachment;
import com.smarttijara.instagram.InstagramProductImageDelivery;
import com.smarttijara.order.CheckoutContextService;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

/** Durable source/batch claim and delivery boundary shared by the existing AI worker and provider sender. */
@Slf4j
@Service
public class ConversationAiTurnService {
    private final JdbcTemplate jdbc;
    private final ConversationRepository repository;
    private final ConversationService conversations;
    private final InstagramMessagingGateway sender;
    private final StringRedisTemplate redis;
    private final Clock clock;
    private final InstagramProperties properties;
    private final TransactionTemplate transaction;
    private final TransactionTemplate independentTransaction;
    private final AtomicBoolean dispatching = new AtomicBoolean();
    private AiReplyMetrics replyMetrics;
    private CheckoutContextService checkoutContext;
    private ConversationMediaRepository media;
    private InstagramProductImageDelivery productImages;

    @Value("${smarttijara.conversation.auto-release-minutes:5}")
    private int autoReleaseMinutes = 5;

    public void setAutoReleaseMinutes(int autoReleaseMinutes) {
        this.autoReleaseMinutes = autoReleaseMinutes;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setMedia(ConversationMediaRepository media, InstagramProductImageDelivery productImages) {
        this.media = media;
        this.productImages = productImages;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setCheckoutContext(CheckoutContextService checkoutContext) { this.checkoutContext = checkoutContext; }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setReplyMetrics(AiReplyMetrics replyMetrics) { this.replyMetrics = replyMetrics; }

    public ConversationAiTurnService(JdbcTemplate jdbc, ConversationRepository repository,
            @Lazy ConversationService conversations, InstagramMessagingGateway sender,
            StringRedisTemplate redis, Clock clock, InstagramProperties properties,
            PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.repository = repository;
        this.conversations = conversations;
        this.sender = sender;
        this.redis = redis;
        this.clock = clock;
        this.properties = properties;
        transaction = new TransactionTemplate(transactionManager);
        independentTransaction = new TransactionTemplate(transactionManager);
        independentTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** Called only for a newly inserted customer message, inside the inbound persistence transaction. */
    public void queue(UUID sellerId, UUID conversationId, String sourceMessageId) {
        transaction.executeWithoutResult(tx -> {
            Conversation conversation = owned(sellerId, conversationId);
            Source existing = source(sellerId, conversationId, sourceMessageId);
            boolean channelAiEnabled = isInstagramAiEnabled(sellerId);
            if (channelAiEnabled) {
                autoResumeIfTakeoverExpired(conversation);
            }
            boolean eligible = properties.isEnabled() && channelAiEnabled && eligible(conversation)
                    && existing != null && existing.metadata().aiSource();
            UUID requestId = UUID.randomUUID();
            int changed = jdbc.update("""
                    UPDATE conversation_messages SET ai_processing_status=?,ai_request_id=?,ai_updated_at=NOW()
                    WHERE seller_id=? AND conversation_id=? AND provider_message_id=? AND role='CUSTOMER'
                        AND ai_processing_status IS NULL
                    """, eligible ? "QUEUED" : "SKIPPED", requestId, sellerId, conversationId, sourceMessageId);
            String ineligibleReason = !channelAiEnabled ? "CHANNEL_AI_DISABLED" : "CONVERSATION_NOT_AI_MANAGED";
            if (changed == 1) stage("INSTAGRAM_AI_ELIGIBILITY", requestId,
                    eligible ? "ELIGIBLE" : "NOT_ELIGIBLE", eligible ? "AI_MANAGED" : ineligibleReason);
        });
    }

    @Async("webhookExecutor")
    @Scheduled(fixedDelayString = "${smarttijara.instagram.ai-dispatch-delay-ms:1000}")
    public void dispatchQueued() {
        if (!properties.isEnabled() || !dispatching.compareAndSet(false, true)) return;
        try {
            expireStaleTurns();
            for (int i = 0; i < 50; i++) {
                UUID dispatched = transaction.execute(tx -> {
                    List<Map<String, Object>> rows = jdbc.queryForList("""
                            SELECT m.id,m.seller_id,m.conversation_id,m.integration_id,m.provider_message_id,
                                m.content,m.occurred_at,m.ai_request_id,m.source_kind,m.source_subtype,m.attachment_count,c.provider_external_id
                            FROM conversation_messages m JOIN conversations c ON c.id=m.conversation_id
                            WHERE m.ai_processing_status='QUEUED' AND m.role='CUSTOMER' AND c.channel='INSTAGRAM'
                            ORDER BY m.id LIMIT 1 FOR UPDATE OF m SKIP LOCKED
                            """);
                    if (rows.isEmpty()) return null;
                    Map<String, Object> row = rows.get(0);
                    Map<String, String> event = new LinkedHashMap<>();
                    event.put("channel", "INSTAGRAM");
                    event.put("sellerId", row.get("seller_id").toString());
                    event.put("conversationId", row.get("conversation_id").toString());
                    event.put("integrationId", row.get("integration_id").toString());
                    event.put("externalParticipantId", (String) row.get("provider_external_id"));
                    event.put("messageId", (String) row.get("provider_message_id"));
                    event.put("text", (String) row.get("content"));
                    var sourceMetadata = InstagramSourceMetadata.fromStored((String) row.get("source_kind"),
                            (String) row.get("source_subtype"), row.get("attachment_count") == null ? null
                                    : ((Number) row.get("attachment_count")).intValue(), (String) row.get("content"));
                    if (!sourceMetadata.aiSource()) {
                        markSource(((Number) row.get("id")).longValue(), "SKIPPED");
                        return (UUID) row.get("ai_request_id");
                    }
                    event.put("messageType", sourceMetadata.semanticText() ? "text"
                            : sourceMetadata.kind() == InstagramSourceMetadata.Kind.SUPPORTED_MEDIA ? "image"
                            : sourceMetadata.kind() == InstagramSourceMetadata.Kind.UNKNOWN_EVENT ? "unknown" : "unsupported");
                    event.put("sourceKind", sourceMetadata.kind().name());
                    event.put("sourceSubtype", sourceMetadata.subtype().name());
                    if (sourceMetadata.attachmentCount() != null)
                        event.put("attachmentCount", sourceMetadata.attachmentCount().toString());
                    event.put("timestamp", ((Timestamp) row.get("occurred_at")).toInstant().toString());
                    event.put("requestId", row.get("ai_request_id").toString());
                    if (redis.opsForStream().add("chat:events", event) == null)
                        throw new IllegalStateException("AI stream publication unavailable.");
                    jdbc.update("UPDATE conversation_messages SET ai_processing_status='DISPATCHED',ai_updated_at=NOW() WHERE id=? AND ai_processing_status='QUEUED'",
                            row.get("id"));
                    return (UUID) row.get("ai_request_id");
                });
                if (dispatched == null) break;
                stage("AI_DISPATCH", dispatched, "PUBLISHED", "QUEUED_SOURCE");
            }
        } catch (RuntimeException ignored) {
            // The source remains queued after rollback. Never include Redis/provider exception text.
            stage("AI_DISPATCH", null, "FAILED", "STREAM_UNAVAILABLE");
        } finally {
            dispatching.set(false);
        }
    }

    public ClaimResponse claim(ClaimRequest request) {
        BatchClaimResponse batch = claimBatch(new BatchClaimRequest(request.sellerId(), request.conversationId(),
                List.of(request.sourceMessageId()), request.classification()));
        return new ClaimResponse(batch.result(), batch.reason(), batch.requestId(), batch.conversation(),
                batch.history(), batch.messages().isEmpty() ? null : batch.messages().get(0), batch.checkoutContext(),
                batch.checkoutIntakeHistory());
    }

    /** Readmission precedes the common Redis buffer: a terminal/stale replay cannot extend its quiet window. */
    public AdmissionResponse admit(AdmissionRequest request) {
        return transaction.execute(tx -> {
            Conversation conversation = owned(request.sellerId(), request.conversationId());
            if (!request.integrationId().equals(conversation.getIntegrationId()))
                return new AdmissionResponse(false, "SOURCE_OWNER_MISMATCH");
            autoResumeIfTakeoverExpired(conversation);
            if (!properties.isEnabled() || !eligible(conversation) || !connected(conversation))
                return new AdmissionResponse(false, "CONVERSATION_NOT_AI_MANAGED");
            Boolean queued = jdbc.queryForObject("""
                    SELECT EXISTS(SELECT 1 FROM conversation_messages
                    WHERE seller_id=? AND conversation_id=? AND provider_message_id=? AND role='CUSTOMER'
                        AND ai_request_id=? AND ai_processing_status IN ('QUEUED','DISPATCHED') AND ai_updated_at>=?
                        AND (source_kind IS NULL OR source_kind NOT IN ('AUXILIARY_EVENT','IGNORED_EVENT')))
                    """, Boolean.class, request.sellerId(), request.conversationId(), request.sourceMessageId(),
                    request.requestId(), Timestamp.from(Instant.now(clock).minus(Duration.ofMinutes(5))));
            return new AdmissionResponse(Boolean.TRUE.equals(queued),
                    Boolean.TRUE.equals(queued) ? "SOURCE_QUEUED" : "SOURCE_ALREADY_HANDLED_OR_STALE");
        });
    }

    /** One shared request UUID binds every fresh source consumed by a single generation/reply. */
    public BatchClaimResponse claimBatch(BatchClaimRequest request) {
        if (request.sourceMessageIds() == null || request.sourceMessageIds().isEmpty()
                || request.sourceMessageIds().size() > 50
                || request.sourceMessageIds().stream().anyMatch(id -> id == null || id.isBlank() || id.length() > 512)
                || new HashSet<>(request.sourceMessageIds()).size() != request.sourceMessageIds().size())
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "INVALID_BATCH_SOURCES");
        return transaction.execute(tx -> {
            Conversation conversation = owned(request.sellerId(), request.conversationId());
            Instant contextCutoff = Instant.now(clock);
            List<BoundSource> requested = new ArrayList<>();
            for (String id : request.sourceMessageIds()) {
                Source source = source(request.sellerId(), request.conversationId(), id);
                // Validate the complete ownership set before any source transition.
                if (source == null) return skippedBatch(conversation, null, "SOURCE_NOT_FOUND");
                requested.add(new BoundSource(id, source));
            }
            List<BoundSource> fresh = requested.stream()
                    .filter(item -> "QUEUED".equals(item.source().status()) || "DISPATCHED".equals(item.source().status()))
                    .filter(item -> item.source().updatedAt() != null
                            && !item.source().updatedAt().isBefore(Instant.now(clock).minus(Duration.ofMinutes(5))))
                    .sorted(Comparator.comparingLong(item -> item.source().id())).toList();
            if (fresh.isEmpty()) return skippedBatch(conversation, requested.get(0).source().requestId(), "SOURCE_ALREADY_CLAIMED");
            Source first = fresh.get(0).source();
            // Durable send/fail identity remains the first inserted source; display/model order follows provider time.
            List<BoundSource> chronologicalSources = fresh.stream().sorted(Comparator
                    .comparing((BoundSource item) -> item.source().occurredAt())
                    .thenComparingLong(item -> item.source().id())).toList();
            Source earliestTurn = chronologicalSources.get(0).source();
            boolean channelAiEnabled = isInstagramAiEnabled(conversation.getSellerId());
            if (channelAiEnabled) {
                autoResumeIfTakeoverExpired(conversation);
            }
            if (!properties.isEnabled() || !channelAiEnabled || !eligible(conversation) || !connected(conversation)) {
                fresh.forEach(item -> markSource(item.source().id(), "SKIPPED"));
                String reason = !channelAiEnabled ? "CHANNEL_AI_DISABLED" : "CONVERSATION_NOT_AI_MANAGED";
                return skippedBatch(conversation, first.requestId(), reason);
            }
            if (!(MessageClassifier.AI_HANDLING.equals(request.classification()) || MessageClassifier.HOT_LEAD.equals(request.classification())
                    || MessageClassifier.REQUIRES_ATTENTION.equals(request.classification())))
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "INVALID_CLASSIFICATION");
            // Business classification is based only on authoritative persisted user text.
            // A stream replay or attachment label cannot manufacture a handoff or commercial intent.
            String classification = MessageClassifier.AI_HANDLING;
            for (BoundSource item : fresh) {
                if (!item.source().metadata().semanticText()) continue;
                String current = MessageClassifier.classify(item.source().content());
                if (MessageClassifier.REQUIRES_ATTENTION.equals(current)) {
                    classification = current;
                    break;
                }
                if (MessageClassifier.HOT_LEAD.equals(current)) classification = current;
            }
            if (MessageClassifier.REQUIRES_ATTENTION.equals(classification)) {
                fresh.forEach(item -> markSource(item.source().id(), "SKIPPED"));
                escalate(conversation);
                return skippedBatch(conversation, first.requestId(), "CLASSIFICATION_REQUIRES_ATTENTION");
            }
            UUID batchId = fresh.size() == 1 ? first.requestId() : UUID.randomUUID();
            for (BoundSource item : fresh) {
                int claimed = jdbc.update("""
                        UPDATE conversation_messages SET ai_processing_status='GENERATING',ai_request_id=?,ai_updated_at=NOW()
                        WHERE id=? AND ai_processing_status IN ('QUEUED','DISPATCHED')
                        """, batchId, item.source().id());
                if (claimed != 1) throw new IllegalStateException("Durable batch claim unavailable.");
            }
            if (MessageClassifier.HOT_LEAD.equals(classification)) {
                conversation.setStatus(MessageClassifier.HOT_LEAD);
                repository.save(conversation);
            }
            List<HistoryMessage> history = jdbc.query("""
                    SELECT role,content,occurred_at FROM conversation_messages m
                    WHERE m.seller_id=? AND m.conversation_id=? AND (
                        (((m.role='CUSTOMER' AND (m.source_kind='SUPPORTED_TEXT'
                                OR (m.source_kind IS NULL AND m.content<>?)))
                            OR (m.role='HUMAN' AND (m.delivery_status IS NULL OR m.delivery_status='SENT')))
                            AND m.id<? AND (m.occurred_at<? OR (m.occurred_at=? AND m.id<?))) OR
                        (m.role='AI' AND m.delivery_status='SENT' AND m.occurred_at<=? AND EXISTS (
                            SELECT 1 FROM conversation_messages prior_source
                            WHERE prior_source.seller_id=m.seller_id AND prior_source.conversation_id=m.conversation_id
                                AND prior_source.role='CUSTOMER' AND prior_source.provider_message_id=m.source_message_id
                                AND prior_source.id<?
                        )))
                    ORDER BY m.occurred_at DESC,m.id DESC LIMIT 20
                    """, (rs, row) -> new HistoryMessage(rs.getString("role"), rs.getString("content"),
                            rs.getTimestamp("occurred_at").toInstant()),
                    request.sellerId(), request.conversationId(), InstagramSourceMetadata.LEGACY_ATTACHMENT_PLACEHOLDER,
                    first.id(), Timestamp.from(earliestTurn.occurredAt()),
                    Timestamp.from(earliestTurn.occurredAt()), earliestTurn.id(), Timestamp.from(contextCutoff), first.id());
            history = new ArrayList<>(history);
            java.util.Collections.reverse(history);
            log.info("event=AI_CONTEXT_HISTORY_LOADED request_id={} seller_id={} conversation_id={} channel=INSTAGRAM history_message_count={} batch_source_count={} history_character_count={} customer_role_count={} human_role_count={} ai_role_count={} oldest_message_timestamp={} newest_history_timestamp={}",
                    batchId, request.sellerId(), request.conversationId(), history.size(), fresh.size(),
                    history.stream().mapToInt(message -> message.content().codePointCount(0, message.content().length())).sum(),
                    history.stream().filter(message -> "CUSTOMER".equals(message.role())).count(),
                    history.stream().filter(message -> "HUMAN".equals(message.role())).count(),
                    history.stream().filter(message -> "AI".equals(message.role())).count(),
                    history.isEmpty() ? null : history.get(0).createdAt(),
                    history.isEmpty() ? null : history.get(history.size() - 1).createdAt());
            for (BoundSource item : fresh) log.info(
                    "event=INSTAGRAM_AI_BATCH_SOURCE_BOUND channel=INSTAGRAM request_id={} source_request_id={} timestamp={}",
                    batchId, item.source().requestId(), Instant.now());
            stage("INSTAGRAM_AI_BATCH_CLAIMED", batchId, "CLAIMED", "DURABLE_SOURCES");
            var checkout = checkoutContext == null ? CheckoutContextService.ContextResponse.none("CHECKOUT_NOT_READY")
                    : checkoutContext.context(new CheckoutContextService.ContextRequest(request.sellerId(),
                            request.conversationId(), fresh.get(0).messageId(), batchId));
            return new BatchClaimResponse("CLAIMED", "AI_MANAGED", batchId,
                    ConversationDTOs.ConversationSummary.fromEntity(conversation, 0), history,
                    chronologicalSources.stream().map(item -> sourceMessage(request.sellerId(), request.conversationId(), item)).toList(),
                    fresh.get(0).messageId(), checkout,
                    checkoutIntakeHistory(conversation, first.id(), earliestTurn.occurredAt()));
        });
    }

    /** Retain current-intake customer statements without widening the ordinary chat history.
     * These facts never authorize an order; CheckoutContextService independently verifies its proof.
     */
    private List<HistoryMessage> checkoutIntakeHistory(Conversation conversation, long currentSourceId, Instant cutoff) {
        var rows = jdbc.queryForList("""
                SELECT c.checkout_context::text AS context,i.connection_generation FROM conversations c
                JOIN seller_integrations i ON i.id=c.integration_id AND i.seller_id=c.seller_id
                WHERE c.seller_id=? AND c.id=? AND c.channel='INSTAGRAM'
                    AND i.provider='INSTAGRAM' AND i.status='CONNECTED' AND (i.token_expires_at>NOW() OR i.token_non_expiring)
                    AND c.checkout_context IS NOT NULL
                """, conversation.getSellerId(), conversation.getId());
        if (rows.isEmpty()) return List.of();
        long intakeStart;
        try {
            var mapper = new com.fasterxml.jackson.databind.ObjectMapper()
                    .registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule());
            var context = mapper.readTree((String) rows.get(0).get("context"));
            if (!context.path("cancelledAt").isNull() && !context.path("cancelledAt").isMissingNode()
                    || !context.path("orderId").isNull() && !context.path("orderId").isMissingNode()
                    || !conversation.getIntegrationId().toString().equals(context.path("integrationId").asText())
                    || context.path("generation").asLong(-1) != ((Number) rows.get(0).get("connection_generation")).longValue())
                return List.of();
            Instant created = mapper.treeToValue(context.get("createdAt"), Instant.class);
            if (created == null || created.isAfter(Instant.now(clock))
                    || created.isBefore(Instant.now(clock).minus(Duration.ofHours(24)))) return List.of();
            intakeStart = context.path("intakeStart").asLong(0);
            if (intakeStart < 1 || intakeStart >= currentSourceId) return List.of();
        } catch (RuntimeException | java.io.IOException invalidStoredContext) {
            return List.of();
        }
        List<HistoryMessage> messages = jdbc.query("""
                SELECT content,occurred_at FROM conversation_messages
                WHERE seller_id=? AND conversation_id=? AND integration_id=? AND role='CUSTOMER'
                    AND id>=? AND id<? AND occurred_at<=?
                    AND (source_kind='SUPPORTED_TEXT' OR (source_kind IS NULL AND content<>?))
                ORDER BY occurred_at,id LIMIT 40
                """, (rs, row) -> new HistoryMessage("CUSTOMER", rs.getString("content"),
                        rs.getTimestamp("occurred_at").toInstant()), conversation.getSellerId(), conversation.getId(),
                conversation.getIntegrationId(), intakeStart, currentSourceId, Timestamp.from(cutoff),
                InstagramSourceMetadata.LEGACY_ATTACHMENT_PLACEHOLDER);
        List<HistoryMessage> bounded = new ArrayList<>();
        int characters = 0;
        for (var message : messages) {
            if (message.content() == null || characters + message.content().length() > 8000) break;
            bounded.add(message);
            characters += message.content().length();
        }
        return List.copyOf(bounded);
    }

    public void fail(FailRequest request) {
        independentTransaction.executeWithoutResult(tx -> {
            Conversation conversation = owned(request.sellerId(), request.conversationId());
            Source source = source(request.sellerId(), request.conversationId(), request.sourceMessageId());
            if (source == null || !request.requestId().equals(source.requestId()) || !"GENERATING".equals(source.status())) return;
            requireCanonicalSource(request.sellerId(), request.conversationId(), source, request.requestId());
            markBatch(request.sellerId(), request.conversationId(), request.requestId(), "FAILED");
            escalate(conversation);
            stage("AI_RESPONSE_GENERATION", source.requestId(), "FAILED", request.reason().name());
        });
    }

    /** Consume a non-semantic legacy batch without inference, outbound side effects or business escalation. */
    public void complete(CompleteRequest request) {
        if (request.reason() != CompleteReason.NON_SEMANTIC_ONLY)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "INVALID_COMPLETION_REASON");
        independentTransaction.executeWithoutResult(tx -> {
            Conversation conversation = owned(request.sellerId(), request.conversationId());
            Source source = source(request.sellerId(), request.conversationId(), request.sourceMessageId());
            if (source == null || !request.requestId().equals(source.requestId())
                    || !"GENERATING".equals(source.status()) || !eligible(conversation)) return;
            requireCanonicalSource(request.sellerId(), request.conversationId(), source, request.requestId());
            Boolean nonSemantic = jdbc.queryForObject("""
                    SELECT NOT EXISTS(SELECT 1 FROM conversation_messages
                        WHERE seller_id=? AND conversation_id=? AND ai_request_id=? AND role='CUSTOMER'
                            AND ai_processing_status='GENERATING'
                            AND (source_kind IS NULL OR source_kind NOT IN ('AUXILIARY_EVENT','IGNORED_EVENT')))
                    """, Boolean.class, request.sellerId(), request.conversationId(), request.requestId());
            if (!Boolean.TRUE.equals(nonSemantic))
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "SEMANTIC_SOURCE_CANNOT_BE_COMPLETED_WITHOUT_REPLY");
            markBatch(request.sellerId(), request.conversationId(), request.requestId(), "COMPLETED");
            stage("INSTAGRAM_AI_BATCH_COMPLETED", request.requestId(), "COMPLETED", "NON_SEMANTIC_ONLY");
        });
    }

    public void sendReply(UUID sellerId, UUID conversationId, String sourceMessageId, UUID requestId, String text) {
        sendReply(sellerId, conversationId, sourceMessageId, requestId, text, AiReplyMetadata.LEGACY);
    }

    public String sendReply(UUID sellerId, UUID conversationId, String sourceMessageId, UUID requestId,
            String text, AiReplyMetadata metadata) {
        return sendReply(sellerId, conversationId, sourceMessageId, requestId, text, metadata, null, false);
    }

    public String sendProductImage(UUID sellerId, UUID conversationId, String sourceMessageId, UUID requestId,
            UUID productId, String imageUrl, AiReplyMetadata metadata) {
        InstagramProductImageDelivery.ProductImage productImage;
        try {
            if (!properties.isMediaEnabled() || productImages == null || media == null || metadata.degraded())
                throw new ResponseStatusException(HttpStatus.CONFLICT, "INSTAGRAM_IMAGE_UNAVAILABLE");
            productImage = productImages.prepare(sellerId, productId, imageUrl);
        } catch (RuntimeException preparationFailure) {
            return rejectProductImage(sellerId, conversationId, sourceMessageId, requestId);
        }
        return sendReply(sellerId, conversationId, sourceMessageId, requestId, productImage.content(), metadata, productImage, false);
    }

    /** Prove non-attempt only while excluding every competing reservation for this owned source. */
    public String rejectProductImage(UUID sellerId, UUID conversationId, String sourceMessageId, UUID requestId) {
        if (requestId == null || sourceMessageId == null || sourceMessageId.isBlank())
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "INVALID_AI_REPLY");
        return independentTransaction.execute(tx -> {
            Conversation conversation = owned(sellerId, conversationId);
            Source source = source(sellerId, conversationId, sourceMessageId);
            if (source == null || !requestId.equals(source.requestId()))
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "AI_SOURCE_UNAVAILABLE");
            requireCanonicalSource(sellerId, conversationId, source, requestId);
            if (!"GENERATING".equals(source.status())) return "SKIPPED";
            Boolean reserved = jdbc.queryForObject("""
                    SELECT EXISTS(SELECT 1 FROM conversation_messages
                        WHERE seller_id=? AND conversation_id=? AND source_message_id=? AND role='AI')
                    """, Boolean.class, sellerId, conversationId, sourceMessageId);
            if (!Boolean.FALSE.equals(reserved)) return "SKIPPED";
            markBatch(sellerId, conversationId, requestId, "FAILED");
            escalate(conversation);
            stage("INSTAGRAM_MEDIA_SEND_FAILED", requestId, "NOT_ATTEMPTED", "MEDIA_PRE_SEND_REJECTED");
            return "NOT_ATTEMPTED";
        });
    }

    public String sendOrderReceipt(UUID sellerId, UUID conversationId, String sourceMessageId, UUID requestId,
            UUID orderId, String languageHint, AiReplyMetadata metadata) {
        if (metadata.degraded()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "INVALID_ORDER_RECEIPT");
        List<String> receipts = jdbc.query("""
                SELECT o.order_number,o.total_amount,o.currency FROM orders o JOIN conversations c ON c.id=o.conversation_id AND c.seller_id=o.seller_id
                WHERE o.id=? AND o.seller_id=? AND o.conversation_id=? AND o.status='CONFIRMED' AND c.channel='INSTAGRAM'
                    AND c.checkout_context->>'orderId'=? AND c.checkout_context->>'integrationId'=c.integration_id::text
                    AND EXISTS(SELECT 1 FROM seller_integrations i WHERE i.id=c.integration_id
                        AND (c.checkout_context->>'generation')::bigint=i.connection_generation)
                """, (row, index) -> {
                    var amount = row.getBigDecimal("total_amount");
                    if (amount == null || amount.signum() < 0 || !"MAD".equals(row.getString("currency")))
                        throw new ResponseStatusException(HttpStatus.CONFLICT, "INVALID_ORDER_RECEIPT");
                    String number = "#CMD-" + String.format(java.util.Locale.ROOT, "%06d", row.getLong("order_number"));
                    String total = amount.setScale(2, java.math.RoundingMode.UNNECESSARY).toPlainString() + " MAD";
                    if (languageHint != null && languageHint.matches("(?s).*[\\p{IsArabic}].*"))
                        return "تم تسجيل وتأكيد طلبك " + ".\nالمجموع: " + total;
                    if (languageHint != null && languageHint.toLowerCase(java.util.Locale.ROOT).contains("your order"))
                        return "Your order " + number + " has been recorded and confirmed.\nTotal: " + total;
                    return "Votre commande " + number + " a été enregistrée et confirmée.\nTotal : " + total;
                }, orderId, sellerId, conversationId, orderId.toString());
        if (receipts.size() != 1) throw new ResponseStatusException(HttpStatus.CONFLICT, "INVALID_ORDER_RECEIPT");
        String result = sendReply(sellerId, conversationId, sourceMessageId, requestId, receipts.get(0), metadata, null, true);
        if ("SENT".equals(result)) stage("INSTAGRAM_ORDER_CONFIRMATION_SENT", requestId, result, "PERSISTED_ORDER_RECEIPT");
        return result;
    }

    public String deliveredContent(UUID sellerId, UUID conversationId, String sourceMessageId, UUID requestId) {
        return jdbc.query("""
                SELECT content FROM conversation_messages WHERE seller_id=? AND conversation_id=? AND source_message_id=?
                    AND ai_request_id=? AND role='AI' AND delivery_status='SENT'
                """, (row, index) -> row.getString("content"), sellerId, conversationId, sourceMessageId, requestId)
                .stream().findFirst().orElse(null);
    }

    private String sendReply(UUID sellerId, UUID conversationId, String sourceMessageId, UUID requestId,
            String text, AiReplyMetadata metadata, InstagramProductImageDelivery.ProductImage productImage, boolean verifiedReceipt) {
        metadata = AiReplyMetadata.from(metadata.generationOutcome(), metadata.failureCategory());
        final AiReplyMetadata classification = metadata;
        if (requestId == null || text == null || text.isBlank() || text.length() > 8000)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "INVALID_AI_REPLY");
        String reply = verifiedReceipt ? text : CustomerMessageSanitizer.forCustomer(text);
        Prepared prepared = independentTransaction.execute(tx -> {
            Conversation conversation = owned(sellerId, conversationId);
            Source source = source(sellerId, conversationId, sourceMessageId);
            if (source == null || !requestId.equals(source.requestId()))
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "AI_SOURCE_UNAVAILABLE");
            requireCanonicalSource(sellerId, conversationId, source, requestId);
            if (!"GENERATING".equals(source.status())) return null;
            String temporaryId = "ai." + UUID.randomUUID();
            Instant now = Instant.now(clock);
            int inserted = jdbc.update("""
                    INSERT INTO conversation_messages(seller_id,conversation_id,integration_id,provider_message_id,
                        role,content,occurred_at,delivery_status,source_message_id,ai_request_id,client_side_correlation_id,ai_updated_at,
                        generation_outcome,failure_category)
                    VALUES (?,?,?,?,'AI',?,?,'SENDING',?,?,?,NOW(),?,?)
                    ON CONFLICT (conversation_id,source_message_id) WHERE role='AI' AND source_message_id IS NOT NULL DO NOTHING
                    """, sellerId, conversationId, conversation.getIntegrationId(), temporaryId,
                    reply, Timestamp.from(now), sourceMessageId, requestId, requestId.toString(),
                    classification.generationOutcome(), classification.failureCategory());
            if (inserted == 0) return null;
            if (productImage != null) media.attachProduct(sellerId, conversationId, temporaryId, productImage.productId(),
                    productImage.url(), productImage.mimeType(), productImage.sizeBytes());
            jdbc.update("UPDATE conversation_messages SET ai_updated_at=NOW() WHERE seller_id=? AND conversation_id=? AND ai_request_id=? AND role='CUSTOMER'",
                    sellerId, conversationId, requestId);
            publishReplyUpdate(conversation, temporaryId, reply, "SENDING", now, requestId.toString(), classification);
            stage("AI_RESPONSE_GENERATION", requestId, classification.degraded() ? "DEGRADED" : "SUCCESS",
                    classification.degraded() ? classification.failureCategory() : "GENERATED_REPLY");
            return new Prepared(temporaryId, now, classification);
        });
        if (prepared == null) {
            stage("INSTAGRAM_SEND", requestId, "SKIPPED", "SOURCE_ALREADY_HANDLED");
            return "SKIPPED";
        }
        stage("OUTBOUND_MESSAGE_CREATED", requestId, "SENDING", "DURABLE_REPLY");
        String sendOutcome = independentTransaction.execute(tx -> {
            Conversation conversation = owned(sellerId, conversationId);
            Source source = source(sellerId, conversationId, sourceMessageId);
            if (source == null || !requestId.equals(source.requestId()) || !"GENERATING".equals(source.status())
                    || !properties.isEnabled() || !eligible(conversation) || !connected(conversation)) {
                finishFailed(conversation, source, prepared, reply, requestId, "CONVERSATION_NOT_AI_MANAGED", false);
                return "SKIPPED";
            }
            stage("INSTAGRAM_SEND_STARTED", requestId, "STARTED", "AI_MANAGED");
            if (classification.degraded()) stage("AI_FALLBACK_SEND_STARTED", requestId, "STARTED", classification.failureCategory());
            boolean providerAttempted = false;
            try {
                if (productImage != null) productImages.verifyCurrent(sellerId, productImage);
                if (productImage != null) stage("INSTAGRAM_MEDIA_SEND_STARTED", requestId, "STARTED", "CATALOG_IMAGE");
                providerAttempted = true;
                String providerId = productImage == null
                        ? sender.sendText(sellerId, conversation.getIntegrationId(), conversation.getProviderExternalId(), reply, conversation.getLastCustomerMessageAt())
                        : sender.sendImage(sellerId, conversation.getIntegrationId(), conversation.getProviderExternalId(), productImage.url(), conversation.getLastCustomerMessageAt());
                if (providerId == null || providerId.isBlank() || providerId.length() > 512)
                    throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "INVALID_PROVIDER_MESSAGE_ID");
                int updated = jdbc.update("""
                        UPDATE conversation_messages SET provider_message_id=?,delivery_status='SENT',ai_updated_at=NOW()
                        WHERE seller_id=? AND conversation_id=? AND provider_message_id=? AND delivery_status='SENDING'
                        """, providerId, sellerId, conversationId, prepared.messageId());
                if (updated != 1) throw new IllegalStateException("Outbound reply transition unavailable.");
                markBatch(sellerId, conversationId, requestId, "COMPLETED");
                publishReplyUpdate(conversation, providerId, reply, "SENT", prepared.occurredAt(), requestId.toString(), classification);
                return "SENT";
            } catch (RuntimeException failure) {
                if (productImage != null) stage("INSTAGRAM_MEDIA_SEND_FAILED", requestId, "FAILED", safeSendReason(failure));
                finishFailed(conversation, source, prepared, reply, requestId, safeSendReason(failure), true);
                return providerAttempted ? "UNKNOWN" : "NOT_ATTEMPTED";
            }
        });
        if ("SENT".equals(sendOutcome)) {
            if (productImage != null) stage("INSTAGRAM_MEDIA_SEND_SUCCESS", requestId, "SENT", "PROVIDER_ACCEPTED");
            stage("INSTAGRAM_SEND_SUCCESS", requestId, "SENT", "PROVIDER_ACCEPTED");
            if (classification.degraded()) stage("AI_FALLBACK_SEND_SUCCEEDED", requestId, "SENT", classification.failureCategory());
            if (replyMetrics != null) replyMetrics.sent("INSTAGRAM", classification);
            return "SENT";
        }
        return sendOutcome == null ? "UNKNOWN" : sendOutcome;
    }

    private void finishFailed(Conversation conversation, Source source, Prepared prepared, String reply,
            UUID requestId, String reason, boolean escalation) {
        jdbc.update("""
                UPDATE conversation_messages SET delivery_status='FAILED',ai_updated_at=NOW()
                WHERE seller_id=? AND conversation_id=? AND provider_message_id=? AND delivery_status='SENDING'
                """, conversation.getSellerId(), conversation.getId(), prepared.messageId());
        if (source != null && "GENERATING".equals(source.status()))
            markBatch(conversation.getSellerId(), conversation.getId(), requestId, escalation ? "FAILED" : "SKIPPED");
        if (escalation) escalate(conversation);
        publishReplyUpdate(conversation, prepared.messageId(), reply, "FAILED", prepared.occurredAt(), requestId.toString(), prepared.metadata());
        stage("INSTAGRAM_SEND_FAILED", requestId, "FAILED", reason);
        if (prepared.metadata().degraded()) stage(escalation ? "AI_FALLBACK_SEND_FAILED" : "AI_FALLBACK_SEND_SKIPPED",
                requestId, escalation ? "FAILED" : "SKIPPED", prepared.metadata().failureCategory());
        if (escalation && replyMetrics != null) replyMetrics.failed("INSTAGRAM", prepared.metadata());
    }

    private void escalate(Conversation conversation) {
        if (!eligible(conversation)) return;
        conversation.setStatus(MessageClassifier.REQUIRES_ATTENTION);
        conversation.setPriorityScore(Math.max(conversation.getPriorityScore() == null ? 0 : conversation.getPriorityScore(), 50));
        conversations.publishProviderConversationUpdate(conversation);
    }

    private Conversation owned(UUID sellerId, UUID conversationId) {
        Conversation conversation = repository.lockBySellerIdAndId(sellerId, conversationId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "CONVERSATION_UNAVAILABLE"));
        if (!conversation.isInstagram()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "CONVERSATION_UNAVAILABLE");
        return conversation;
    }

    private Source source(UUID sellerId, UUID conversationId, String messageId) {
        List<Source> rows = jdbc.query("""
                SELECT id,content,occurred_at,ai_processing_status,ai_request_id,ai_updated_at,source_kind,source_subtype,attachment_count FROM conversation_messages
                WHERE seller_id=? AND conversation_id=? AND provider_message_id=? AND role='CUSTOMER'
                """, (rs, row) -> new Source(rs.getLong("id"), rs.getString("content"),
                rs.getTimestamp("occurred_at").toInstant(), rs.getString("ai_processing_status"),
                rs.getObject("ai_request_id", UUID.class), rs.getTimestamp("ai_updated_at") == null ? null :
                        rs.getTimestamp("ai_updated_at").toInstant(), InstagramSourceMetadata.fromStored(rs.getString("source_kind"),
                        rs.getString("source_subtype"), rs.getObject("attachment_count", Integer.class), rs.getString("content"))),
                sellerId, conversationId, messageId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private void markSource(long id, String status) {
        jdbc.update("UPDATE conversation_messages SET ai_processing_status=?,ai_updated_at=NOW() WHERE id=?", status, id);
    }

    private void markBatch(UUID sellerId, UUID conversationId, UUID requestId, String status) {
        jdbc.update("""
                UPDATE conversation_messages SET ai_processing_status=?,ai_updated_at=NOW()
                WHERE seller_id=? AND conversation_id=? AND ai_request_id=? AND role='CUSTOMER'
                    AND ai_processing_status='GENERATING'
                """, status, sellerId, conversationId, requestId);
    }

    private void requireCanonicalSource(UUID sellerId, UUID conversationId, Source source, UUID requestId) {
        Long firstId = jdbc.queryForObject("""
                SELECT MIN(id) FROM conversation_messages
                WHERE seller_id=? AND conversation_id=? AND ai_request_id=? AND role='CUSTOMER'
                """, Long.class, sellerId, conversationId, requestId);
        if (firstId == null || firstId != source.id())
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "INVALID_BATCH_SOURCE_ANCHOR");
    }

    /** Called inside the same conversation row lock as takeover/resolve; release never revives these sources. */
    public void cancelPending(UUID sellerId, UUID conversationId) {
        transaction.executeWithoutResult(tx -> {
            Conversation conversation = owned(sellerId, conversationId);
            jdbc.update("""
                    UPDATE conversation_messages SET ai_processing_status='SKIPPED',ai_updated_at=NOW()
                    WHERE seller_id=? AND conversation_id=? AND role='CUSTOMER'
                        AND ai_processing_status IN ('QUEUED','DISPATCHED','GENERATING')
                    """, sellerId, conversationId);
            // Human takeover/resolve invalidates an unconfirmed quote. A consumed command remains
            // durable so returning to AI cannot turn a repeated confirmation into another order.
            if (checkoutContext != null) jdbc.update("""
                    UPDATE conversations SET checkout_context=jsonb_build_object('cancelledAt',NOW()) WHERE seller_id=? AND id=?
                        AND (checkout_context IS NULL OR checkout_context->>'orderId' IS NULL)
                    """, sellerId, conversationId);
            List<Map<String, Object>> replies = jdbc.queryForList("""
                    UPDATE conversation_messages SET delivery_status='FAILED',ai_updated_at=NOW()
                    WHERE seller_id=? AND conversation_id=? AND role='AI' AND delivery_status='SENDING'
                    RETURNING provider_message_id,content,occurred_at,ai_request_id,generation_outcome,failure_category
                    """, sellerId, conversationId);
            for (Map<String, Object> reply : replies) {
                UUID requestId = (UUID) reply.get("ai_request_id");
                publishReplyUpdate(conversation, (String) reply.get("provider_message_id"),
                        (String) reply.get("content"), "FAILED", ((Timestamp) reply.get("occurred_at")).toInstant(),
                        requestId == null ? null : requestId.toString(), replyMetadata(reply));
                stage("INSTAGRAM_AI_BATCH_CANCELLED", requestId, "SKIPPED", "HUMAN_CONTROL_OR_CLOSED");
            }
        });
    }

    /** Terminal recovery only: a lost claim/send response never restarts inference or resends a reply. */
    public void expireStaleTurns() {
        Instant cutoff = Instant.now(clock).minus(Duration.ofMinutes(5));
        List<Map<String, Object>> candidates = jdbc.queryForList("""
                SELECT m.seller_id,m.conversation_id,m.provider_message_id,m.ai_request_id
                FROM conversation_messages m JOIN conversations c ON c.id=m.conversation_id
                WHERE c.channel='INSTAGRAM' AND m.role='CUSTOMER'
                    AND m.ai_processing_status IN ('QUEUED','DISPATCHED','GENERATING')
                    AND m.ai_updated_at<? ORDER BY m.id LIMIT 50
                """, Timestamp.from(cutoff));
        for (Map<String, Object> candidate : candidates) {
            independentTransaction.executeWithoutResult(tx -> {
                UUID sellerId = (UUID) candidate.get("seller_id"), conversationId = (UUID) candidate.get("conversation_id");
                Conversation conversation = owned(sellerId, conversationId);
                UUID requestId = (UUID) candidate.get("ai_request_id");
                int expired = jdbc.update("""
                        UPDATE conversation_messages SET ai_processing_status=CASE
                            WHEN source_kind IN ('AUXILIARY_EVENT','IGNORED_EVENT') THEN 'SKIPPED' ELSE 'FAILED' END,ai_updated_at=NOW()
                        WHERE seller_id=? AND conversation_id=? AND ai_request_id=? AND role='CUSTOMER'
                            AND ai_processing_status IN ('QUEUED','DISPATCHED','GENERATING')
                            AND EXISTS(SELECT 1 FROM conversation_messages stale
                                WHERE stale.seller_id=? AND stale.conversation_id=? AND stale.ai_request_id=?
                                    AND stale.role='CUSTOMER' AND stale.ai_processing_status IN ('QUEUED','DISPATCHED','GENERATING')
                                    AND stale.ai_updated_at<?)
                        """, sellerId, conversationId, requestId, sellerId, conversationId, requestId, Timestamp.from(cutoff));
                if (expired == 0) return;
                Boolean semantic = jdbc.queryForObject("""
                        SELECT EXISTS(SELECT 1 FROM conversation_messages
                            WHERE seller_id=? AND conversation_id=? AND ai_request_id=? AND role='CUSTOMER'
                                AND (source_kind IS NULL OR source_kind NOT IN ('AUXILIARY_EVENT','IGNORED_EVENT')))
                        """, Boolean.class, sellerId, conversationId, requestId);
                if (!Boolean.TRUE.equals(semantic)) {
                    stage("INSTAGRAM_AI_TURN_EXPIRED", requestId, "SKIPPED", "NON_SEMANTIC_ONLY");
                    return;
                }
                List<Map<String, Object>> pendingReplies = jdbc.queryForList("""
                        UPDATE conversation_messages SET delivery_status='FAILED',ai_updated_at=NOW()
                        WHERE seller_id=? AND conversation_id=? AND ai_request_id=? AND role='AI' AND delivery_status='SENDING'
                        RETURNING provider_message_id,content,occurred_at,generation_outcome,failure_category
                        """, sellerId, conversationId, requestId);
                escalate(conversation);
                for (Map<String, Object> reply : pendingReplies) publishReplyUpdate(conversation,
                        (String) reply.get("provider_message_id"), (String) reply.get("content"), "FAILED",
                        ((Timestamp) reply.get("occurred_at")).toInstant(), requestId.toString(), replyMetadata(reply));
                stage("INSTAGRAM_AI_TURN_EXPIRED", requestId, "FAILED", "STALE_AI_TURN");
            });
        }
    }

    private void publishReplyUpdate(Conversation conversation, String messageId, String text, String delivery,
            Instant occurredAt, String requestId, AiReplyMetadata metadata) {
        if (metadata.legacy()) conversations.publishProviderAiUpdate(conversation, messageId, text, delivery, occurredAt, requestId);
        else conversations.publishProviderAiUpdate(conversation, messageId, text, delivery, occurredAt, requestId, metadata);
    }

    private static AiReplyMetadata replyMetadata(Map<String, Object> row) {
        return AiReplyMetadata.from((String) row.get("generation_outcome"), (String) row.get("failure_category"));
    }

    private boolean autoResumeIfTakeoverExpired(Conversation conversation) {
        if (!conversation.isInstagram() || !MessageClassifier.HUMAN_TAKEN.equals(conversation.getStatus())) {
            return false;
        }
        if (!isInstagramAiEnabled(conversation.getSellerId())) {
            return false;
        }
        Instant lastActivity = conversation.getLastActivity();
        if (lastActivity == null) {
            return false;
        }
        Instant cutoff = Instant.now(clock).minus(autoReleaseMinutes, ChronoUnit.MINUTES);
        if (!lastActivity.isBefore(cutoff)) {
            return false;
        }
        String previousStatus = conversation.getPreviousStatus();
        String restoredStatus = MessageClassifier.HOT_LEAD.equals(previousStatus)
                ? MessageClassifier.HOT_LEAD : MessageClassifier.AI_HANDLING;
        conversation.setStatus(restoredStatus);
        conversation.setPreviousStatus(null);
        conversation.setLastActivity(Instant.now(clock));
        repository.save(conversation);
        log.info("event=CONVERSATION_AI_AUTO_RESUMED channel=INSTAGRAM conversation_id={} seller_id={} reason=TAKEOVER_TIMEOUT_EXPIRED",
                conversation.getId(), conversation.getSellerId());
        conversations.publishProviderConversationUpdate(conversation);
        return true;
    }

    private static boolean eligible(Conversation conversation) {
        return conversation.isInstagram() && (MessageClassifier.AI_HANDLING.equals(conversation.getStatus())
                || MessageClassifier.HOT_LEAD.equals(conversation.getStatus()));
    }

    private boolean isInstagramAiEnabled(UUID sellerId) {
        if (sellerId == null) return true;
        try {
            List<Boolean> list = jdbc.query(
                    "SELECT instagram_ai_enabled FROM sellers WHERE id = ?",
                    (rs, rowNum) -> rs.getBoolean(1),
                    sellerId
            );
            return list == null || list.isEmpty() || Boolean.TRUE.equals(list.get(0));
        } catch (Exception ex) {
            return true;
        }
    }

    private boolean connected(Conversation conversation) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM seller_integrations
                    WHERE id=? AND seller_id=? AND provider='INSTAGRAM' AND status='CONNECTED')
                """, Boolean.class, conversation.getIntegrationId(), conversation.getSellerId()));
    }

    private static BatchClaimResponse skippedBatch(Conversation conversation, UUID requestId, String reason) {
        stage("INSTAGRAM_AI_ELIGIBILITY", requestId, "NOT_ELIGIBLE", reason);
        return new BatchClaimResponse("SKIPPED", reason, requestId,
                ConversationDTOs.ConversationSummary.fromEntity(conversation, 0), List.of(), List.of(), null);
    }

    private static String safeSendReason(RuntimeException failure) {
        if (failure instanceof ResponseStatusException response) {
            if ("INSTAGRAM_REPLY_WINDOW_CLOSED".equals(response.getReason())) return "REPLY_WINDOW_CLOSED";
            if ("INSTAGRAM_RECONNECT_REQUIRED".equals(response.getReason())) return "TOKEN_UNAVAILABLE";
            if (response.getStatusCode() == HttpStatus.CONFLICT) return "TOKEN_OR_WINDOW_UNAVAILABLE";
            if (response.getStatusCode() == HttpStatus.TOO_MANY_REQUESTS) return "RATE_LIMITED";
            if (response.getStatusCode() == HttpStatus.BAD_REQUEST) return "INVALID_OUTBOUND_TEXT";
            if (response.getStatusCode() == HttpStatus.NOT_FOUND) return "INTEGRATION_UNAVAILABLE";
        }
        return "PROVIDER_OR_TRANSPORT_FAILURE";
    }

    private static void stage(String capability, UUID requestId, String result, String reason) {
        log.info("event={} channel=INSTAGRAM request_id={} result={} reason={} timestamp={}",
                capability, requestId, result, reason, Instant.now());
    }

    public record ClaimRequest(@NotNull UUID sellerId, @NotNull UUID conversationId,
            @NotBlank @Size(max = 512) String sourceMessageId, @NotBlank @Size(max = 32) String classification) {}
    public record AdmissionRequest(@NotNull UUID sellerId, @NotNull UUID conversationId, @NotNull UUID integrationId,
            @NotBlank @Size(max = 512) String sourceMessageId, @NotNull UUID requestId) {}
    public record AdmissionResponse(boolean eligible, String reason) {}
    public record BatchClaimRequest(@NotNull UUID sellerId, @NotNull UUID conversationId,
            @NotNull @Size(min = 1, max = 50) List<@NotBlank @Size(max = 512) String> sourceMessageIds,
            @NotBlank @Size(max = 32) String classification) {}
    public enum FailureReason { AI_GENERATION_FAILED, AI_TIMEOUT, AI_HANDOFF, UNSUPPORTED_MEDIA }
    public record FailRequest(@NotNull UUID sellerId, @NotNull UUID conversationId,
            @NotBlank @Size(max = 512) String sourceMessageId, @NotNull UUID requestId, @NotNull FailureReason reason) {}
    public enum CompleteReason { NON_SEMANTIC_ONLY }
    public record CompleteRequest(@NotNull UUID sellerId, @NotNull UUID conversationId,
            @NotBlank @Size(max = 512) String sourceMessageId, @NotNull UUID requestId, @NotNull CompleteReason reason) {}
    public record ClaimResponse(String result, String reason, UUID requestId,
            ConversationDTOs.ConversationSummary conversation, List<HistoryMessage> history, SourceMessage message,
            CheckoutContextService.ContextResponse checkoutContext, List<HistoryMessage> checkoutIntakeHistory) {
        public ClaimResponse(String result, String reason, UUID requestId, ConversationDTOs.ConversationSummary conversation,
                List<HistoryMessage> history, SourceMessage message, CheckoutContextService.ContextResponse checkoutContext) {
            this(result, reason, requestId, conversation, history, message, checkoutContext, List.of());
        }
        public ClaimResponse(String result, String reason, UUID requestId, ConversationDTOs.ConversationSummary conversation,
                List<HistoryMessage> history, SourceMessage message) {
            this(result, reason, requestId, conversation, history, message, null, List.of());
        }
    }
    public record BatchClaimResponse(String result, String reason, UUID requestId,
            ConversationDTOs.ConversationSummary conversation, List<HistoryMessage> history,
            List<SourceMessage> messages, String sourceMessageId, CheckoutContextService.ContextResponse checkoutContext,
            List<HistoryMessage> checkoutIntakeHistory) {
        public BatchClaimResponse(String result, String reason, UUID requestId, ConversationDTOs.ConversationSummary conversation,
                List<HistoryMessage> history, List<SourceMessage> messages, String sourceMessageId,
                CheckoutContextService.ContextResponse checkoutContext) {
            this(result, reason, requestId, conversation, history, messages, sourceMessageId, checkoutContext, List.of());
        }
        public BatchClaimResponse(String result, String reason, UUID requestId, ConversationDTOs.ConversationSummary conversation,
                List<HistoryMessage> history, List<SourceMessage> messages, String sourceMessageId) {
            this(result, reason, requestId, conversation, history, messages, sourceMessageId, null, List.of());
        }
    }
    public record HistoryMessage(String role, String content, Instant createdAt) {
        public HistoryMessage(String role, String content) { this(role, content, null); }
    }
    private SourceMessage sourceMessage(UUID sellerId, UUID conversationId, BoundSource item) {
        var attachments = media == null ? List.<InstagramMessageAttachment>of() : media.attachments(sellerId, conversationId, item.messageId());
        return new SourceMessage(item.messageId(), item.source().content(), item.source().occurredAt(),
                item.source().metadata().kind().name(), item.source().metadata().subtype().name(), item.source().metadata().attachmentCount(),
                attachments.isEmpty() ? null : attachments,
                attachments.isEmpty() ? null : attachments.stream().mapToLong(InstagramMessageAttachment::revision).sum());
    }

    public record SourceMessage(String id, String content, Instant createdAt, String sourceKind, String sourceSubtype, Integer attachmentCount,
            List<InstagramMessageAttachment> attachments, Long mediaRevision) {
        public SourceMessage(String id, String content, Instant createdAt, String sourceKind, String sourceSubtype, Integer attachmentCount) {
            this(id, content, createdAt, sourceKind, sourceSubtype, attachmentCount, null, null);
        }
        public SourceMessage(String id, String content, Instant createdAt) { this(id, content, createdAt, null, null, null); }
    }
    private record Source(long id, String content, Instant occurredAt, String status, UUID requestId, Instant updatedAt,
            InstagramSourceMetadata metadata) {}
    private record BoundSource(String messageId, Source source) {}
    private record Prepared(String messageId, Instant occurredAt, AiReplyMetadata metadata) {}
}
