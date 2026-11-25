package com.smarttijara.conversation;

import com.smarttijara.common.CustomerMessageSanitizer;
import com.smarttijara.conversation.AiTurnModels.OrderReceiptCommand;
import com.smarttijara.conversation.AiTurnModels.Prepared;
import com.smarttijara.conversation.AiTurnModels.ProductImageReplyCommand;
import com.smarttijara.conversation.AiTurnModels.ReplyDeliveryCommand;
import com.smarttijara.conversation.AiTurnModels.ReplyUpdateCommand;
import com.smarttijara.conversation.AiTurnModels.RuntimeAdapters;
import com.smarttijara.conversation.AiTurnModels.SendFailureCommand;
import com.smarttijara.conversation.AiTurnModels.Source;
import com.smarttijara.conversation.ConversationAiTurnService.CompleteReason;
import com.smarttijara.conversation.ConversationAiTurnService.CompleteRequest;
import com.smarttijara.conversation.ConversationAiTurnService.FailRequest;
import com.smarttijara.instagram.InstagramMediaUrlPolicy;
import com.smarttijara.instagram.InstagramProductImageDelivery;
import com.smarttijara.product.OutboundProductMedia;
import com.smarttijara.product.ProductChannelMediaFanout;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Executes durable reply reservation, Instagram provider send/image/receipt delivery, and failure transitions. */
class AiReplyDeliveryService {
    private final AiTurnPersistenceSupport store;
    private final InstagramMessagingGateway sender;
    private final RuntimeAdapters adapters;

    private record DeliveryAttempt(
            Conversation conversation,
            Source source,
            ReplyDeliveryCommand command,
            Prepared prepared,
            String reply) {}

    AiReplyDeliveryService(
            AiTurnPersistenceSupport store,
            InstagramMessagingGateway sender,
            RuntimeAdapters adapters) {
        this.store = store;
        this.sender = sender;
        this.adapters = adapters;
    }

    void fail(FailRequest request) {
        store.independentTx().executeWithoutResult(tx -> {
            Conversation conversation = store.owned(request.sellerId(), request.conversationId());
            Source source = store.source(request.sellerId(), request.conversationId(), request.sourceMessageId());
            if (!isGeneratingSourceForRequest(source, request.requestId())) {
                return;
            }
            store.requireCanonicalSource(request.sellerId(), request.conversationId(), source, request.requestId());
            store.markBatch(request.sellerId(), request.conversationId(), request.requestId(), "FAILED");
            store.escalate(conversation);
            AiTurnModels.stage("AI_RESPONSE_GENERATION", source.requestId(), "FAILED", request.reason().name());
        });
    }

    /** Consume a non-semantic legacy batch without inference, outbound side effects or business escalation. */
    void complete(CompleteRequest request) {
        if (request.reason() != CompleteReason.NON_SEMANTIC_ONLY) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "INVALID_COMPLETION_REASON");
        }
        store.independentTx().executeWithoutResult(tx -> {
            Conversation conversation = store.owned(request.sellerId(), request.conversationId());
            Source source = store.source(request.sellerId(), request.conversationId(), request.sourceMessageId());
            if (!isEligibleGeneratingBatch(conversation, source, request.requestId())) {
                return;
            }
            store.requireCanonicalSource(request.sellerId(), request.conversationId(), source, request.requestId());
            verifyNoSemanticSourcesInBatch(request);
            store.markBatch(request.sellerId(), request.conversationId(), request.requestId(), "COMPLETED");
            AiTurnModels.stage("INSTAGRAM_AI_BATCH_COMPLETED", request.requestId(), "COMPLETED", "NON_SEMANTIC_ONLY");
        });
    }

    private static boolean isEligibleGeneratingBatch(Conversation conversation, Source source, UUID requestId) {
        return isGeneratingSourceForRequest(source, requestId) && AiTurnModels.isConversationEligible(conversation);
    }

    private void verifyNoSemanticSourcesInBatch(CompleteRequest request) {
        Boolean nonSemantic = store.jdbc().queryForObject("""
                SELECT NOT EXISTS(SELECT 1 FROM conversation_messages
                    WHERE seller_id=? AND conversation_id=? AND ai_request_id=? AND role='CUSTOMER'
                        AND ai_processing_status='GENERATING'
                        AND (source_kind IS NULL OR source_kind NOT IN ('AUXILIARY_EVENT','IGNORED_EVENT')))
                """, Boolean.class, request.sellerId(), request.conversationId(), request.requestId());
        if (!Boolean.TRUE.equals(nonSemantic)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "SEMANTIC_SOURCE_CANNOT_BE_COMPLETED_WITHOUT_REPLY");
        }
    }

    String sendProductImage(ProductImageReplyCommand cmd) {
        InstagramProductImageDelivery.ProductImage productImage;
        try {
            if (!canPrepareProductImage(cmd.metadata())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "INSTAGRAM_IMAGE_UNAVAILABLE");
            }
            productImage = adapters.productImages.prepare(cmd.sellerId(), cmd.productId(), cmd.imageUrl());
        } catch (RuntimeException preparationFailure) {
            return rejectProductImage(cmd.sellerId(), cmd.conversationId(), cmd.sourceMessageId(), cmd.requestId());
        }
        return sendReply(cmd.toDeliveryCommand(productImage));
    }

    private boolean canPrepareProductImage(AiReplyMetadata metadata) {
        if (!adapters.properties.isMediaEnabled() || adapters.productImages == null) {
            return false;
        }
        return adapters.media != null && !metadata.degraded();
    }

    /** Prove non-attempt only while excluding every competing reservation for this owned source. */
    String rejectProductImage(UUID sellerId, UUID conversationId, String sourceMessageId, UUID requestId) {
        if (requestId == null || isBlankSourceId(sourceMessageId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "INVALID_AI_REPLY");
        }
        return store.independentTx().execute(tx -> {
            Conversation conversation = store.owned(sellerId, conversationId);
            Source source = requireMatchingSource(sellerId, conversationId, sourceMessageId, requestId);
            if (!"GENERATING".equals(source.status())) {
                return "SKIPPED";
            }
            if (hasExistingAiReservation(sellerId, conversationId, sourceMessageId)) {
                return "SKIPPED";
            }
            store.markBatch(sellerId, conversationId, requestId, "FAILED");
            store.escalate(conversation);
            AiTurnModels.stage("INSTAGRAM_MEDIA_SEND_FAILED", requestId, "NOT_ATTEMPTED", "MEDIA_PRE_SEND_REJECTED");
            return "NOT_ATTEMPTED";
        });
    }

    private static boolean isBlankSourceId(String sourceMessageId) {
        return sourceMessageId == null || sourceMessageId.isBlank();
    }

    private boolean hasExistingAiReservation(UUID sellerId, UUID conversationId, String sourceMessageId) {
        Boolean reserved = store.jdbc().queryForObject("""
                SELECT EXISTS(SELECT 1 FROM conversation_messages
                    WHERE seller_id=? AND conversation_id=? AND source_message_id=? AND role='AI')
                """, Boolean.class, sellerId, conversationId, sourceMessageId);
        return !Boolean.FALSE.equals(reserved);
    }

    String sendOrderReceipt(OrderReceiptCommand cmd) {
        if (cmd.metadata().degraded()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "INVALID_ORDER_RECEIPT");
        }
        List<String> receipts = store.jdbc().query("""
                SELECT o.order_number,o.total_amount,o.currency FROM orders o JOIN conversations c ON c.id=o.conversation_id AND c.seller_id=o.seller_id
                WHERE o.id=? AND o.seller_id=? AND o.conversation_id=? AND o.status='CONFIRMED' AND c.channel='INSTAGRAM'
                    AND c.checkout_context->>'orderId'=? AND c.checkout_context->>'integrationId'=c.integration_id::text
                    AND EXISTS(SELECT 1 FROM seller_integrations i WHERE i.id=c.integration_id
                        AND (c.checkout_context->>'generation')::bigint=i.connection_generation)
                """, (row, index) -> AiTurnModels.formatOrderReceipt(
                        new AiTurnModels.ReceiptSnapshot(
                                row.getLong("order_number"),
                                row.getBigDecimal("total_amount"),
                                row.getString("currency")),
                        cmd),
                cmd.orderId(), cmd.sellerId(), cmd.conversationId(), cmd.orderId().toString());
        if (receipts.size() != 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "INVALID_ORDER_RECEIPT");
        }
        String result = sendReply(new ReplyDeliveryCommand(
                cmd.sellerId(), cmd.conversationId(), cmd.sourceMessageId(), cmd.requestId(),
                receipts.get(0), cmd.metadata(), null, true, List.of()));
        if ("SENT".equals(result)) {
            AiTurnModels.stage("INSTAGRAM_ORDER_CONFIRMATION_SENT", cmd.requestId(), result, "PERSISTED_ORDER_RECEIPT");
        }
        return result;
    }

    String deliveredContent(UUID sellerId, UUID conversationId, String sourceMessageId, UUID requestId) {
        return store.jdbc().query("""
                SELECT content FROM conversation_messages WHERE seller_id=? AND conversation_id=? AND source_message_id=?
                    AND ai_request_id=? AND role='AI' AND delivery_status='SENT'
                """, (row, index) -> row.getString("content"), sellerId, conversationId, sourceMessageId, requestId)
                .stream()
                .findFirst()
                .orElse(null);
    }

    String sendReply(ReplyDeliveryCommand rawCommand) {
        AiReplyMetadata classification = AiReplyMetadata.from(
                rawCommand.metadata().generationOutcome(), rawCommand.metadata().failureCategory());
        ReplyDeliveryCommand cmd = rawCommand.withReplyMetadata(classification);
        validateReplyCommand(cmd);
        String reply = cmd.verifiedReceipt() ? cmd.text() : CustomerMessageSanitizer.forCustomer(cmd.text());
        Prepared prepared = store.independentTx().execute(tx -> reserveOutboundReply(cmd, reply));
        if (prepared == null) {
            AiTurnModels.stage("INSTAGRAM_SEND", cmd.requestId(), "SKIPPED", "SOURCE_ALREADY_HANDLED");
            return "SKIPPED";
        }
        AiTurnModels.stage("OUTBOUND_MESSAGE_CREATED", cmd.requestId(), "SENDING", "DURABLE_REPLY");
        String sendOutcome = store.independentTx().execute(tx -> deliverReservedReply(cmd, prepared, reply));
        if ("SENT".equals(sendOutcome)) {
            emitSendSuccessSignals(cmd.requestId(), classification, cmd.productImage() != null);
            return "SENT";
        }
        return sendOutcome == null ? "UNKNOWN" : sendOutcome;
    }

    private static void validateReplyCommand(ReplyDeliveryCommand cmd) {
        if (cmd.requestId() == null || cmd.text() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "INVALID_AI_REPLY");
        }
        if (cmd.text().isBlank() || cmd.text().length() > 8000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "INVALID_AI_REPLY");
        }
    }

    private Prepared reserveOutboundReply(ReplyDeliveryCommand cmd, String reply) {
        Conversation conversation = store.owned(cmd.sellerId(), cmd.conversationId());
        Source source = requireMatchingSource(cmd.sellerId(), cmd.conversationId(), cmd.sourceMessageId(), cmd.requestId());
        if (!"GENERATING".equals(source.status())) {
            return null;
        }
        String temporaryId = "ai." + UUID.randomUUID();
        Instant now = store.now();
        Prepared prepared = new Prepared(temporaryId, now, cmd.metadata());
        if (!insertSendingReplyRow(conversation, cmd, prepared, reply)) {
            return null;
        }
        attachProductMediaIfPresent(cmd, temporaryId);
        store.jdbc().update(
                "UPDATE conversation_messages SET ai_updated_at=NOW() WHERE seller_id=? AND conversation_id=? AND ai_request_id=? AND role='CUSTOMER'",
                cmd.sellerId(), cmd.conversationId(), cmd.requestId());
        store.publishReplyUpdate(new ReplyUpdateCommand(
                conversation, temporaryId, reply, "SENDING", now, cmd.requestId().toString(), cmd.metadata()));
        AiTurnModels.stage("AI_RESPONSE_GENERATION", cmd.requestId(),
                cmd.metadata().degraded() ? "DEGRADED" : "SUCCESS",
                cmd.metadata().degraded() ? cmd.metadata().failureCategory() : "GENERATED_REPLY");
        return prepared;
    }

    private boolean insertSendingReplyRow(
            Conversation conversation, ReplyDeliveryCommand cmd, Prepared prepared, String reply) {
        int inserted = store.jdbc().update("""
                INSERT INTO conversation_messages(seller_id,conversation_id,integration_id,provider_message_id,
                    role,content,occurred_at,delivery_status,source_message_id,ai_request_id,client_side_correlation_id,ai_updated_at,
                    generation_outcome,failure_category)
                VALUES (?,?,?,?,'AI',?,?,'SENDING',?,?,?,NOW(),?,?)
                ON CONFLICT (conversation_id,source_message_id) WHERE role='AI' AND source_message_id IS NOT NULL DO NOTHING
                """, cmd.sellerId(), cmd.conversationId(), conversation.getIntegrationId(), prepared.messageId(),
                reply, Timestamp.from(prepared.occurredAt()), cmd.sourceMessageId(), cmd.requestId(), cmd.requestId().toString(),
                cmd.metadata().generationOutcome(), cmd.metadata().failureCategory());
        return inserted != 0;
    }

    private void attachProductMediaIfPresent(ReplyDeliveryCommand cmd, String temporaryId) {
        InstagramProductImageDelivery.ProductImage image = cmd.productImage();
        if (image == null) {
            return;
        }
        adapters.media.attachProduct(new ConversationMediaRepository.ProductAttachmentSpec(
                cmd.sellerId(), cmd.conversationId(), temporaryId,
                image.productId(), image.url(), image.mimeType(), image.sizeBytes()));
    }

    private String deliverReservedReply(ReplyDeliveryCommand cmd, Prepared prepared, String reply) {
        Conversation conversation = store.owned(cmd.sellerId(), cmd.conversationId());
        Source source = store.source(cmd.sellerId(), cmd.conversationId(), cmd.sourceMessageId());
        if (!canAttemptDelivery(conversation, source, cmd.requestId())) {
            finishFailed(new SendFailureCommand(
                    conversation, source, prepared, reply, cmd.requestId(), "CONVERSATION_NOT_AI_MANAGED", false));
            return "SKIPPED";
        }
        AiTurnModels.stage("INSTAGRAM_SEND_STARTED", cmd.requestId(), "STARTED", "AI_MANAGED");
        if (cmd.metadata().degraded()) {
            AiTurnModels.stage("AI_FALLBACK_SEND_STARTED", cmd.requestId(), "STARTED", cmd.metadata().failureCategory());
        }
        return attemptProviderDelivery(new DeliveryAttempt(conversation, source, cmd, prepared, reply));
    }

    private boolean canAttemptDelivery(Conversation conversation, Source source, UUID requestId) {
        if (!isGeneratingSourceForRequest(source, requestId) || !adapters.properties.isEnabled()) {
            return false;
        }
        return AiTurnModels.isConversationEligible(conversation) && store.connected(conversation);
    }

    private String attemptProviderDelivery(DeliveryAttempt attempt) {
        ReplyDeliveryCommand cmd = attempt.command();
        boolean providerAttempted = false;
        try {
            if (cmd.productImage() != null) {
                adapters.productImages.verifyCurrent(cmd.sellerId(), cmd.productImage());
                AiTurnModels.stage("INSTAGRAM_MEDIA_SEND_STARTED", cmd.requestId(), "STARTED", "CATALOG_IMAGE");
            }
            providerAttempted = true;
            String providerId = dispatchToProvider(attempt.conversation(), cmd, attempt.reply(), attempt.prepared().messageId());
            markReplySent(attempt, providerId);
            return "SENT";
        } catch (RuntimeException failure) {
            String reason = AiTurnModels.safeSendReason(failure);
            if (cmd.productImage() != null) {
                AiTurnModels.stage("INSTAGRAM_MEDIA_SEND_FAILED", cmd.requestId(), "FAILED", reason);
            }
            finishFailed(new SendFailureCommand(
                    attempt.conversation(), attempt.source(), attempt.prepared(),
                    attempt.reply(), cmd.requestId(), reason, true));
            return providerAttempted ? "UNKNOWN" : "NOT_ATTEMPTED";
        }
    }

    private String dispatchToProvider(Conversation conversation, ReplyDeliveryCommand cmd, String reply, String reservedMessageId) {
        if (cmd.gallery() != null && !cmd.gallery().isEmpty()) {
            return dispatchGallery(conversation, cmd, reply, reservedMessageId);
        }
        String providerId = cmd.productImage() == null
                ? sender.sendText(cmd.sellerId(), conversation.getIntegrationId(),
                        conversation.getProviderExternalId(), reply, conversation.getLastCustomerMessageAt())
                : sender.sendImage(cmd.sellerId(), conversation.getIntegrationId(),
                        conversation.getProviderExternalId(), cmd.productImage().url(),
                        conversation.getLastCustomerMessageAt());
        if (!isValidProviderMessageId(providerId)) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "INVALID_PROVIDER_MESSAGE_ID");
        }
        return providerId;
    }

    private String dispatchGallery(Conversation conversation, ReplyDeliveryCommand cmd, String reply, String reservedMessageId) {
        String[] providerId = new String[1];
        ProductChannelMediaFanout.Result result = ProductChannelMediaFanout.send(cmd.gallery(), new ProductChannelMediaFanout.Transport() {
            @Override
            public boolean sendText() {
                providerId[0] = sender.sendText(cmd.sellerId(), conversation.getIntegrationId(),
                        conversation.getProviderExternalId(), reply, conversation.getLastCustomerMessageAt());
                return isValidProviderMessageId(providerId[0]);
            }

            @Override
            public boolean sendAsset(OutboundProductMedia asset) {
                verifyOutbound(asset);
                String sent = "video".equals(asset.mediaType())
                        ? sender.sendVideo(new InstagramMessagingGateway.VideoSendCommand(
                                cmd.sellerId(), conversation.getIntegrationId(),
                                conversation.getProviderExternalId(), asset.url(), conversation.getLastCustomerMessageAt()))
                        : sender.sendImage(cmd.sellerId(), conversation.getIntegrationId(),
                                conversation.getProviderExternalId(), asset.url(), conversation.getLastCustomerMessageAt());
                return isValidProviderMessageId(sent);
            }
        });
        if (!result.textSent()) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "INVALID_PROVIDER_MESSAGE_ID");
        }
        if (adapters.media != null) {
            for (ProductChannelMediaFanout.AssetResult step : result.assets()) {
                adapters.media.attachPrepared(new ConversationMediaRepository.PreparedAttachmentSpec(
                        cmd.sellerId(),
                        cmd.conversationId(),
                        reservedMessageId,
                        step.asset(),
                        step.sent() ? "READY" : "FAILED"));
            }
        }
        return providerId[0];
    }

    private void verifyOutbound(OutboundProductMedia asset) {
        InstagramMediaUrlPolicy policy = adapters.outboundMedia;
        if (policy == null || asset.url() == null) {
            return;
        }
        policy.downloadOutbound(asset.url(), "video".equals(asset.mediaType()) ? "video" : "image");
    }

    private static boolean isValidProviderMessageId(String providerId) {
        return providerId != null && !providerId.isBlank() && providerId.length() <= 512;
    }

    private void markReplySent(DeliveryAttempt attempt, String providerId) {
        ReplyDeliveryCommand cmd = attempt.command();
        int updated = store.jdbc().update("""
                UPDATE conversation_messages SET provider_message_id=?,delivery_status='SENT',ai_updated_at=NOW()
                WHERE seller_id=? AND conversation_id=? AND provider_message_id=? AND delivery_status='SENDING'
                """, providerId, cmd.sellerId(), cmd.conversationId(), attempt.prepared().messageId());
        if (updated != 1) {
            throw new IllegalStateException("Outbound reply transition unavailable.");
        }
        store.markBatch(cmd.sellerId(), cmd.conversationId(), cmd.requestId(), "COMPLETED");
        store.publishReplyUpdate(new ReplyUpdateCommand(
                attempt.conversation(), providerId, attempt.reply(), "SENT", attempt.prepared().occurredAt(),
                cmd.requestId().toString(), cmd.metadata()));
    }

    private void emitSendSuccessSignals(UUID requestId, AiReplyMetadata classification, boolean hasProductImage) {
        if (hasProductImage) {
            AiTurnModels.stage("INSTAGRAM_MEDIA_SEND_SUCCESS", requestId, "SENT", "PROVIDER_ACCEPTED");
        }
        AiTurnModels.stage("INSTAGRAM_SEND_SUCCESS", requestId, "SENT", "PROVIDER_ACCEPTED");
        if (classification.degraded()) {
            AiTurnModels.stage("AI_FALLBACK_SEND_SUCCEEDED", requestId, "SENT", classification.failureCategory());
        }
        if (adapters.replyMetrics != null) {
            adapters.replyMetrics.sent("INSTAGRAM", classification);
        }
    }

    private void finishFailed(SendFailureCommand failure) {
        Conversation conversation = failure.conversation();
        store.jdbc().update("""
                UPDATE conversation_messages SET delivery_status='FAILED',ai_updated_at=NOW()
                WHERE seller_id=? AND conversation_id=? AND provider_message_id=? AND delivery_status='SENDING'
                """, conversation.getSellerId(), conversation.getId(), failure.prepared().messageId());
        if (failure.source() != null && "GENERATING".equals(failure.source().status())) {
            store.markBatch(conversation.getSellerId(), conversation.getId(),
                    failure.requestId(), failure.escalation() ? "FAILED" : "SKIPPED");
        }
        if (failure.escalation()) {
            store.escalate(conversation);
        }
        store.publishReplyUpdate(new ReplyUpdateCommand(
                conversation, failure.prepared().messageId(), failure.reply(), "FAILED",
                failure.prepared().occurredAt(), failure.requestId().toString(), failure.prepared().metadata()));
        emitSendFailureSignals(failure);
    }

    private void emitSendFailureSignals(SendFailureCommand failure) {
        AiTurnModels.stage("INSTAGRAM_SEND_FAILED", failure.requestId(), "FAILED", failure.reason());
        AiReplyMetadata metadata = failure.prepared().metadata();
        if (metadata.degraded()) {
            AiTurnModels.stage(
                    failure.escalation() ? "AI_FALLBACK_SEND_FAILED" : "AI_FALLBACK_SEND_SKIPPED",
                    failure.requestId(),
                    failure.escalation() ? "FAILED" : "SKIPPED",
                    metadata.failureCategory());
        }
        if (failure.escalation() && adapters.replyMetrics != null) {
            adapters.replyMetrics.failed("INSTAGRAM", metadata);
        }
    }

    private Source requireMatchingSource(
            UUID sellerId, UUID conversationId, String sourceMessageId, UUID requestId) {
        Source source = store.source(sellerId, conversationId, sourceMessageId);
        if (source == null || !requestId.equals(source.requestId())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "AI_SOURCE_UNAVAILABLE");
        }
        store.requireCanonicalSource(sellerId, conversationId, source, requestId);
        return source;
    }

    private static boolean isGeneratingSourceForRequest(Source source, UUID requestId) {
        return source != null && requestId.equals(source.requestId()) && "GENERATING".equals(source.status());
    }
}
