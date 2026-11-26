package com.smarttijara.conversation;

import com.smarttijara.conversation.AiTurnModels.BoundSource;
import com.smarttijara.conversation.AiTurnModels.RuntimeAdapters;
import com.smarttijara.conversation.AiTurnModels.Source;
import com.smarttijara.conversation.ConversationAiTurnService.AdmissionRequest;
import com.smarttijara.conversation.ConversationAiTurnService.AdmissionResponse;
import com.smarttijara.conversation.ConversationAiTurnService.BatchClaimRequest;
import com.smarttijara.conversation.ConversationAiTurnService.BatchClaimResponse;
import com.smarttijara.conversation.ConversationAiTurnService.ClaimRequest;
import com.smarttijara.conversation.ConversationAiTurnService.ClaimResponse;
import com.smarttijara.conversation.ConversationAiTurnService.HistoryMessage;
import com.smarttijara.conversation.ConversationAiTurnService.SourceMessage;
import com.smarttijara.instagram.InstagramSourceMetadata;
import com.smarttijara.order.CheckoutContextService;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Handles Instagram AI turn queueing, stream dispatch, readmission checks, and durable batch claiming. */
class AiTurnClaimService {
    private final AiTurnPersistenceSupport store;
    private final AiTurnIntakeHistoryMapper historyMapper;
    private final StringRedisTemplate redis;
    private final RuntimeAdapters adapters;

    private record ClaimedBatchSpec(
            Conversation conversation,
            UUID batchId,
            List<BoundSource> fresh,
            List<BoundSource> chronologicalSources,
            Instant contextCutoff) {}

    AiTurnClaimService(
            AiTurnPersistenceSupport store,
            AiTurnIntakeHistoryMapper historyMapper,
            StringRedisTemplate redis,
            RuntimeAdapters adapters) {
        this.store = store;
        this.historyMapper = historyMapper;
        this.redis = redis;
        this.adapters = adapters;
    }

    /** Called only for a newly inserted customer message, inside the inbound persistence transaction. */
    void queue(UUID sellerId, UUID conversationId, String sourceMessageId) {
        store.tx().executeWithoutResult(tx -> {
            Conversation conversation = store.owned(sellerId, conversationId);
            Source existing = store.source(sellerId, conversationId, sourceMessageId);
            boolean channelAiEnabled = store.isInstagramAiEnabled(sellerId);
            if (channelAiEnabled) {
                store.autoResumeIfTakeoverExpired(conversation, adapters.autoReleaseMinutes);
            }
            boolean eligible = isQueueEligible(conversation, existing, channelAiEnabled);
            UUID requestId = UUID.randomUUID();
            int changed = store.jdbc().update("""
                    UPDATE conversation_messages SET ai_processing_status=?,ai_request_id=?,ai_updated_at=NOW()
                    WHERE seller_id=? AND conversation_id=? AND provider_message_id=? AND role='CUSTOMER'
                        AND ai_processing_status IS NULL
                    """, eligible ? "QUEUED" : "SKIPPED", requestId, sellerId, conversationId, sourceMessageId);
            if (changed == 1) {
                String reason = !channelAiEnabled ? "CHANNEL_AI_DISABLED" : "CONVERSATION_NOT_AI_MANAGED";
                AiTurnModels.stage("INSTAGRAM_AI_ELIGIBILITY", requestId,
                        eligible ? "ELIGIBLE" : "NOT_ELIGIBLE", eligible ? "AI_MANAGED" : reason);
            }
        });
    }

    private boolean isQueueEligible(Conversation conversation, Source existing, boolean channelAiEnabled) {
        if (!adapters.properties.isEnabled() || !channelAiEnabled) {
            return false;
        }
        return AiTurnModels.isConversationEligible(conversation) && existing != null && existing.metadata().aiSource();
    }

    void dispatchQueued() {
        if (!adapters.properties.isEnabled() || !adapters.dispatching.compareAndSet(false, true)) {
            return;
        }
        try {
            store.expireStaleTurns();
            for (int i = 0; i < 50; i++) {
                UUID dispatched = store.tx().execute(tx -> dispatchNextQueuedSource());
                if (dispatched == null) {
                    break;
                }
                AiTurnModels.stage("AI_DISPATCH", dispatched, "PUBLISHED", "QUEUED_SOURCE");
            }
        } catch (RuntimeException ignored) {
            // The source remains queued after rollback. Never include Redis/provider exception text.
            AiTurnModels.stage("AI_DISPATCH", null, "FAILED", "STREAM_UNAVAILABLE");
        } finally {
            adapters.dispatching.set(false);
        }
    }

    private UUID dispatchNextQueuedSource() {
        List<Map<String, Object>> rows = store.jdbc().queryForList("""
                SELECT m.id,m.seller_id,m.conversation_id,m.integration_id,m.provider_message_id,
                    m.content,m.occurred_at,m.ai_request_id,m.source_kind,m.source_subtype,m.attachment_count,c.provider_external_id
                FROM conversation_messages m JOIN conversations c ON c.id=m.conversation_id
                WHERE m.ai_processing_status='QUEUED' AND m.role='CUSTOMER' AND c.channel='INSTAGRAM'
                ORDER BY m.id LIMIT 1 FOR UPDATE OF m SKIP LOCKED
                """);
        if (rows.isEmpty()) {
            return null;
        }
        Map<String, Object> row = rows.get(0);
        InstagramSourceMetadata sourceMetadata = readRowMetadata(row);
        if (!sourceMetadata.aiSource()) {
            store.markSource(((Number) row.get("id")).longValue(), "SKIPPED");
            return (UUID) row.get("ai_request_id");
        }
        Map<String, String> event = buildStreamEvent(row, sourceMetadata);
        if (redis.opsForStream().add("chat:events", event) == null) {
            throw new IllegalStateException("AI stream publication unavailable.");
        }
        store.jdbc().update(
                "UPDATE conversation_messages SET ai_processing_status='DISPATCHED',ai_updated_at=NOW() WHERE id=? AND ai_processing_status='QUEUED'",
                row.get("id"));
        return (UUID) row.get("ai_request_id");
    }

    private static InstagramSourceMetadata readRowMetadata(Map<String, Object> row) {
        Number attachments = (Number) row.get("attachment_count");
        return InstagramSourceMetadata.fromStored(
                (String) row.get("source_kind"),
                (String) row.get("source_subtype"),
                attachments == null ? null : attachments.intValue(),
                (String) row.get("content"));
    }

    private static Map<String, String> buildStreamEvent(
            Map<String, Object> row, InstagramSourceMetadata sourceMetadata) {
        Map<String, String> event = new LinkedHashMap<>();
        event.put("channel", "INSTAGRAM");
        event.put("sellerId", row.get("seller_id").toString());
        event.put("conversationId", row.get("conversation_id").toString());
        event.put("integrationId", row.get("integration_id").toString());
        event.put("externalParticipantId", (String) row.get("provider_external_id"));
        event.put("messageId", (String) row.get("provider_message_id"));
        event.put("text", (String) row.get("content"));
        event.put("messageType", resolveEventMessageType(sourceMetadata));
        event.put("sourceKind", sourceMetadata.kind().name());
        event.put("sourceSubtype", sourceMetadata.subtype().name());
        if (sourceMetadata.attachmentCount() != null) {
            event.put("attachmentCount", sourceMetadata.attachmentCount().toString());
        }
        event.put("timestamp", ((Timestamp) row.get("occurred_at")).toInstant().toString());
        event.put("requestId", row.get("ai_request_id").toString());
        return event;
    }

    private static String resolveEventMessageType(InstagramSourceMetadata sourceMetadata) {
        if (sourceMetadata.semanticText()) {
            return "text";
        }
        if (sourceMetadata.kind() == InstagramSourceMetadata.Kind.SUPPORTED_MEDIA) {
            return "image";
        }
        return sourceMetadata.kind() == InstagramSourceMetadata.Kind.UNKNOWN_EVENT ? "unknown" : "unsupported";
    }

    /** Readmission precedes the common Redis buffer: a terminal/stale replay cannot extend its quiet window. */
    AdmissionResponse admit(AdmissionRequest request) {
        return store.tx().execute(tx -> {
            Conversation conversation = store.owned(request.sellerId(), request.conversationId());
            if (!request.integrationId().equals(conversation.getIntegrationId())) {
                return new AdmissionResponse(false, "SOURCE_OWNER_MISMATCH");
            }
            store.autoResumeIfTakeoverExpired(conversation, adapters.autoReleaseMinutes);
            if (!canAdmitTurn(conversation)) {
                return new AdmissionResponse(false, "CONVERSATION_NOT_AI_MANAGED");
            }
            Boolean queued = store.jdbc().queryForObject("""
                    SELECT EXISTS(SELECT 1 FROM conversation_messages
                    WHERE seller_id=? AND conversation_id=? AND provider_message_id=? AND role='CUSTOMER'
                        AND ai_request_id=? AND ai_processing_status IN ('QUEUED','DISPATCHED') AND ai_updated_at>=?
                        AND (source_kind IS NULL OR source_kind NOT IN ('AUXILIARY_EVENT','IGNORED_EVENT')))
                    """, Boolean.class, request.sellerId(), request.conversationId(), request.sourceMessageId(),
                    request.requestId(), Timestamp.from(store.now().minus(Duration.ofMinutes(5))));
            boolean admitted = Boolean.TRUE.equals(queued);
            return new AdmissionResponse(admitted, admitted ? "SOURCE_QUEUED" : "SOURCE_ALREADY_HANDLED_OR_STALE");
        });
    }

    private boolean canAdmitTurn(Conversation conversation) {
        if (!adapters.properties.isEnabled() || !AiTurnModels.isConversationEligible(conversation)) {
            return false;
        }
        return store.connected(conversation);
    }

    ClaimResponse claim(ClaimRequest request) {
        BatchClaimResponse batch = claimBatch(new BatchClaimRequest(
                request.sellerId(), request.conversationId(), List.of(request.sourceMessageId()), request.classification()));
        return new ClaimResponse(
                batch.result(),
                batch.reason(),
                batch.requestId(),
                batch.conversation(),
                batch.history(),
                batch.messages().isEmpty() ? null : batch.messages().get(0),
                batch.checkoutContext(),
                batch.checkoutIntakeHistory());
    }

    /** One shared request UUID binds every fresh source consumed by a single generation/reply. */
    BatchClaimResponse claimBatch(BatchClaimRequest request) {
        validateBatchSources(request.sourceMessageIds());
        return store.tx().execute(tx -> executeClaimBatch(request));
    }

    private static void validateBatchSources(List<String> sourceMessageIds) {
        if (!hasValidBatchSize(sourceMessageIds)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "INVALID_BATCH_SOURCES");
        }
        if (sourceMessageIds.stream().anyMatch(AiTurnClaimService::isInvalidSourceMessageId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "INVALID_BATCH_SOURCES");
        }
        if (new HashSet<>(sourceMessageIds).size() != sourceMessageIds.size()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "INVALID_BATCH_SOURCES");
        }
    }

    private static boolean hasValidBatchSize(List<String> sourceMessageIds) {
        if (sourceMessageIds == null || sourceMessageIds.isEmpty()) {
            return false;
        }
        return sourceMessageIds.size() <= 50;
    }

    private static boolean isInvalidSourceMessageId(String id) {
        if (id == null || id.isBlank()) {
            return true;
        }
        return id.length() > 512;
    }

    private BatchClaimResponse executeClaimBatch(BatchClaimRequest request) {
        Conversation conversation = store.owned(request.sellerId(), request.conversationId());
        Instant contextCutoff = store.now();
        List<BoundSource> requested = loadRequestedSources(request);
        if (requested == null) {
            return skippedBatch(conversation, null, "SOURCE_NOT_FOUND");
        }
        List<BoundSource> fresh = selectFreshOrderedSources(requested);
        if (fresh.isEmpty()) {
            return skippedBatch(conversation, requested.get(0).source().requestId(), "SOURCE_ALREADY_CLAIMED");
        }
        return evaluateAndClaimFreshBatch(request, conversation, fresh, contextCutoff);
    }

    private List<BoundSource> loadRequestedSources(BatchClaimRequest request) {
        List<BoundSource> requested = new ArrayList<>();
        for (String id : request.sourceMessageIds()) {
            Source source = store.source(request.sellerId(), request.conversationId(), id);
            // Validate the complete ownership set before any source transition.
            if (source == null) {
                return null;
            }
            requested.add(new BoundSource(id, source));
        }
        return requested;
    }

    private List<BoundSource> selectFreshOrderedSources(List<BoundSource> requested) {
        Instant freshnessCutoff = store.now().minus(Duration.ofMinutes(5));
        return requested.stream()
                .filter(item -> isFreshClaimableSource(item.source(), freshnessCutoff))
                .sorted(Comparator.comparingLong(item -> item.source().id()))
                .toList();
    }

    private static boolean isFreshClaimableSource(Source source, Instant freshnessCutoff) {
        if (!"QUEUED".equals(source.status()) && !"DISPATCHED".equals(source.status())) {
            return false;
        }
        return source.updatedAt() != null && !source.updatedAt().isBefore(freshnessCutoff);
    }

    private BatchClaimResponse evaluateAndClaimFreshBatch(
            BatchClaimRequest request, Conversation conversation, List<BoundSource> fresh, Instant contextCutoff) {
        Source first = fresh.get(0).source();
        boolean channelAiEnabled = store.isInstagramAiEnabled(conversation.getSellerId());
        if (channelAiEnabled) {
            store.autoResumeIfTakeoverExpired(conversation, adapters.autoReleaseMinutes);
        }
        if (!isBatchAiEligible(conversation, channelAiEnabled)) {
            fresh.forEach(item -> store.markSource(item.source().id(), "SKIPPED"));
            return skippedBatch(conversation, first.requestId(),
                    !channelAiEnabled ? "CHANNEL_AI_DISABLED" : "CONVERSATION_NOT_AI_MANAGED");
        }
        if (!AiTurnModels.isValidClassification(request.classification())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "INVALID_CLASSIFICATION");
        }
        String classification = resolveAuthoritativeClassification(fresh);
        if (MessageClassifier.REQUIRES_ATTENTION.equals(classification)) {
            fresh.forEach(item -> store.markSource(item.source().id(), "SKIPPED"));
            store.escalate(conversation);
            return skippedBatch(conversation, first.requestId(), "CLASSIFICATION_REQUIRES_ATTENTION");
        }
        return commitAndBuildClaimedBatch(conversation, fresh, classification, contextCutoff);
    }

    private boolean isBatchAiEligible(Conversation conversation, boolean channelAiEnabled) {
        if (!adapters.properties.isEnabled() || !channelAiEnabled) {
            return false;
        }
        return AiTurnModels.isConversationEligible(conversation) && store.connected(conversation);
    }

    /** Business classification is based only on authoritative persisted user text. */
    private static String resolveAuthoritativeClassification(List<BoundSource> fresh) {
        String classification = MessageClassifier.AI_HANDLING;
        for (BoundSource item : fresh) {
            if (!item.source().metadata().semanticText()) {
                continue;
            }
            String current = MessageClassifier.classify(item.source().content());
            if (MessageClassifier.REQUIRES_ATTENTION.equals(current)) {
                return current;
            }
            if (MessageClassifier.HOT_LEAD.equals(current)) {
                classification = current;
            }
        }
        return classification;
    }

    private BatchClaimResponse commitAndBuildClaimedBatch(
            Conversation conversation, List<BoundSource> fresh, String classification, Instant contextCutoff) {
        Source first = fresh.get(0).source();
        UUID batchId = fresh.size() == 1 ? first.requestId() : UUID.randomUUID();
        claimDurableBatchSources(fresh, batchId);
        if (MessageClassifier.HOT_LEAD.equals(classification)
                && MessageClassifier.AI_HANDLING.equals(conversation.getStatus())) {
            conversation.setStatus(MessageClassifier.HOT_LEAD);
            store.repository().save(conversation);
        }
        // Durable send/fail identity remains the first inserted source; display/model order follows provider time.
        List<BoundSource> chronologicalSources = fresh.stream()
                .sorted(Comparator.comparing((BoundSource item) -> item.source().occurredAt())
                        .thenComparingLong(item -> item.source().id()))
                .toList();
        return buildClaimedBatchResponse(new ClaimedBatchSpec(
                conversation, batchId, fresh, chronologicalSources, contextCutoff));
    }

    private void claimDurableBatchSources(List<BoundSource> fresh, UUID batchId) {
        for (BoundSource item : fresh) {
            int claimed = store.jdbc().update("""
                    UPDATE conversation_messages SET ai_processing_status='GENERATING',ai_request_id=?,ai_updated_at=NOW()
                    WHERE id=? AND ai_processing_status IN ('QUEUED','DISPATCHED')
                    """, batchId, item.source().id());
            if (claimed != 1) {
                throw new IllegalStateException("Durable batch claim unavailable.");
            }
        }
    }

    private BatchClaimResponse buildClaimedBatchResponse(ClaimedBatchSpec spec) {
        Conversation conversation = spec.conversation();
        Source first = spec.fresh().get(0).source();
        Source earliestTurn = spec.chronologicalSources().get(0).source();
        List<HistoryMessage> history = historyMapper.loadClaimContextHistory(
                conversation, first, earliestTurn, spec.contextCutoff());
        historyMapper.logHistoryLoaded(spec.batchId(), conversation, history, spec.fresh().size());
        logBatchSourcesBound(spec.batchId(), spec.fresh());
        AiTurnModels.stage("INSTAGRAM_AI_BATCH_CLAIMED", spec.batchId(), "CLAIMED", "DURABLE_SOURCES");
        CheckoutContextService.ContextResponse checkout = resolveCheckoutContext(
                conversation, spec.fresh().get(0).messageId(), spec.batchId());
        List<SourceMessage> messages = spec.chronologicalSources().stream()
                .map(item -> historyMapper.toSourceMessage(conversation.getSellerId(), conversation.getId(), item))
                .toList();
        List<HistoryMessage> intakeHistory = historyMapper.checkoutIntakeHistory(
                conversation, first.id(), earliestTurn.occurredAt());
        return new BatchClaimResponse(
                "CLAIMED", "AI_MANAGED", spec.batchId(),
                ConversationDTOs.ConversationSummary.fromEntity(conversation, 0),
                history, messages, spec.fresh().get(0).messageId(), checkout, intakeHistory);
    }

    private void logBatchSourcesBound(UUID batchId, List<BoundSource> fresh) {
        for (BoundSource item : fresh) {
            AiTurnModels.auditLog().info(
                    "event=INSTAGRAM_AI_BATCH_SOURCE_BOUND channel=INSTAGRAM request_id={} source_request_id={} timestamp={}",
                    batchId, item.source().requestId(), Instant.now());
        }
    }

    private CheckoutContextService.ContextResponse resolveCheckoutContext(
            Conversation conversation, String sourceMessageId, UUID batchId) {
        var checkout = adapters.checkoutContext;
        if (checkout == null) {
            return CheckoutContextService.ContextResponse.none("CHECKOUT_NOT_READY");
        }
        return checkout.context(new CheckoutContextService.ContextRequest(
                conversation.getSellerId(), conversation.getId(), sourceMessageId, batchId));
    }

    private static BatchClaimResponse skippedBatch(Conversation conversation, UUID requestId, String reason) {
        AiTurnModels.stage("INSTAGRAM_AI_ELIGIBILITY", requestId, "NOT_ELIGIBLE", reason);
        return new BatchClaimResponse(
                "SKIPPED",
                reason,
                requestId,
                ConversationDTOs.ConversationSummary.fromEntity(conversation, 0),
                List.of(),
                List.of(),
                null,
                null,
                List.of());
    }
}
