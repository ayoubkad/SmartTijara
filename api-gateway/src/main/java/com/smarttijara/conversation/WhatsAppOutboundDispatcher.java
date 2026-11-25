package com.smarttijara.conversation;

import com.smarttijara.common.CustomerMessageSanitizer;
import com.smarttijara.conversation.ConversationCommands.AiReplyHistoryEntry;
import com.smarttijara.conversation.ConversationCommands.HistoryAppendCommand;
import com.smarttijara.conversation.ConversationCommands.ManualMessageCommand;
import com.smarttijara.conversation.ConversationCommands.ProviderHistoryCommand;
import com.smarttijara.conversation.ConversationCommands.RuntimeAdapters;
import com.smarttijara.conversation.ConversationCommands.WhatsAppReplyCommand;
import com.smarttijara.conversation.ConversationMediaRepository.PreparedAttachmentSpec;
import com.smarttijara.webhook.EvolutionApiService;
import java.time.Instant;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

/** Sends manual merchant replies and durably reserved WhatsApp AI replies through Evolution/Instagram. */
@RequiredArgsConstructor
@Slf4j
class WhatsAppOutboundDispatcher {
    private final ConversationPersistenceGateway persistence;
    private final ConversationMessagePublisher publisher;
    private final ProviderHistorySyncService historySync;
    private final EvolutionApiService evolutionApiService;

    private record ManualReplySpec(Conversation conversation, String customerMessage, String correlationId) {}

    private record WhatsAppDispatchResult(boolean accepted, RuntimeException failure) {}

    private record ReplyTransition(String status, String reason) {}

    private record ReservedWhatsAppReply(
            UUID sellerId,
            UUID conversationId,
            String phone,
            String messageId,
            String customerReply,
            WhatsAppReplyCommand command,
            AiReplyMetadata classification) {
        String remoteJid() {
            return phone.contains("@") ? phone : phone + "@s.whatsapp.net";
        }
    }

    ConversationDTOs.ConversationSummary sendMessage(ManualMessageCommand cmd) {
        if (!StringUtils.hasText(cmd.message())) {
            throw new IllegalArgumentException("Message must not be blank.");
        }
        Conversation conversation = persistence.findOwnedConversationForMutation(cmd.sellerId(), cmd.conversationId());
        if (!MessageClassifier.HUMAN_TAKEN.equals(conversation.getStatus())) {
            throw new IllegalArgumentException("Conversation must be taken over before sending a manual reply.");
        }
        ManualReplySpec spec = new ManualReplySpec(
                conversation, CustomerMessageSanitizer.forCustomer(cmd.message().trim()), cmd.clientSideCorrelationId());
        if (conversation.isInstagram()) {
            return sendManualInstagramReply(spec);
        }
        return sendManualWhatsAppReply(spec);
    }

    private ConversationDTOs.ConversationSummary sendManualInstagramReply(ManualReplySpec spec) {
        persistence.requireInstagramSupport();
        Conversation conversation = spec.conversation();
        String messageId = persistence.adapters().instagramMessagingGateway.sendText(
                conversation.getSellerId(), conversation.getIntegrationId(), conversation.getProviderExternalId(),
                spec.customerMessage(), conversation.getLastCustomerMessageAt());
        if (!StringUtils.hasText(messageId) || messageId.length() > 512) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "INSTAGRAM_INVALID_MESSAGE_ID");
        }
        historySync.recordProviderHistory(new ProviderHistoryCommand(
                conversation, messageId, spec.customerMessage(), "HUMAN", Instant.now(), spec.correlationId(), null));
        return ConversationDTOs.ConversationSummary.fromEntity(conversation, 0);
    }

    private ConversationDTOs.ConversationSummary sendManualWhatsAppReply(ManualReplySpec spec) {
        Conversation conversation = spec.conversation();
        persistence.requireWhatsAppAvailable(conversation.getSellerId());
        evolutionApiService.sendTextMessage(
                conversation.getSellerId(), ConversationCommands.toRemoteJid(conversation), spec.customerMessage());
        String messageId = historySync.appendHistory(new HistoryAppendCommand(
                conversation.getSellerId(), conversation.getCustomerPhone(), "HUMAN", spec.customerMessage(),
                null, null, conversation.getId(), spec.correlationId(), AiReplyMetadata.LEGACY));
        conversation.setLastMessage(spec.customerMessage());
        conversation.setLastMessageRole("HUMAN");
        conversation.setLastMessageId(messageId);
        conversation.setLastActivity(Instant.now());
        Conversation saved = persistence.conversations().save(conversation);
        publisher.publish(saved);
        return ConversationDTOs.ConversationSummary.fromEntity(saved, 0);
    }

    /** Serialize the send boundary with human takeover; only provider-accepted replies become AI history. */
    boolean dispatchWhatsAppAiReply(WhatsAppReplyCommand cmd) {
        AiReplyMetadata classification = AiReplyMetadata.from(cmd.metadata().generationOutcome(), cmd.metadata().failureCategory());
        validateOutboundReplyCommand(cmd, classification);
        String phone = ConversationCommands.normalizePhone(cmd.customerPhone());
        UUID conversationId = persistence.conversations().findOwnedWhatsAppIdByPhone(cmd.sellerId(), phone).orElse(null);
        if (!cmd.expectedConversationId().equals(conversationId)) {
            return false;
        }
        String customerReply = CustomerMessageSanitizer.forCustomer(cmd.reply());
        String messageId = "ai." + UUID.randomUUID();
        UUID intent = UUID.fromString(messageId.substring(3));
        ReservedWhatsAppReply reserved = new ReservedWhatsAppReply(
                cmd.sellerId(), conversationId, phone, messageId, customerReply, cmd, classification);
        if (!reserveOutboundMessageRow(reserved, intent)) {
            return false;
        }
        WhatsAppDispatchResult result = persistence.adapters().outboundTransaction
                .execute(tx -> executeReservedProviderSend(reserved));
        return finalizeDispatchResult(reserved, result);
    }

    private void validateOutboundReplyCommand(WhatsAppReplyCommand cmd, AiReplyMetadata classification) {
        if (classification.degraded() && hasDisallowedDegradedExtras(cmd)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "INVALID_DEGRADED_REPLY");
        }
        if (!hasValidSourceBinding(cmd)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "INVALID_AI_SOURCE_BINDING");
        }
        requireOutboundPersistenceReady(persistence.adapters());
    }

    private static void requireOutboundPersistenceReady(RuntimeAdapters adapters) {
        if (adapters.outboundTransaction == null || adapters.outboundJdbc == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "WHATSAPP_REPLY_RESERVATION_UNAVAILABLE");
        }
        if (adapters.whatsAppPurchases == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "WHATSAPP_REPLY_RESERVATION_UNAVAILABLE");
        }
    }

    private static boolean hasDisallowedDegradedExtras(WhatsAppReplyCommand cmd) {
        return cmd.escalationNotice() || StringUtils.hasText(cmd.mediaUrl()) || StringUtils.hasText(cmd.mediaType())
                || (cmd.attachments() != null && !cmd.attachments().isEmpty());
    }

    private static boolean hasValidSourceBinding(WhatsAppReplyCommand cmd) {
        if (cmd.expectedConversationId() == null) {
            return false;
        }
        if (cmd.expectedAiEpoch() == null || cmd.expectedAiEpoch() < 0) {
            return false;
        }
        String sourceId = cmd.sourceMessageId();
        if (!StringUtils.hasText(sourceId) || sourceId.length() > 512) {
            return false;
        }
        return sourceId.equals(sourceId.trim());
    }

    private boolean reserveOutboundMessageRow(ReservedWhatsAppReply reserved, UUID intent) {
        WhatsAppReplyCommand cmd = reserved.command();
        Boolean inserted = persistence.adapters().outboundTransaction.execute(tx -> {
            if (currentWhatsAppReply(reserved) == null) {
                return false;
            }
            return persistence.adapters().outboundJdbc.update("""
                    INSERT INTO conversation_messages(seller_id,conversation_id,integration_id,provider_message_id,
                        role,content,occurred_at,delivery_status,source_message_id,ai_request_id,client_side_correlation_id,
                        ai_updated_at,generation_outcome,failure_category,channel,ai_epoch)
                    VALUES (?,?,NULL,?,'AI',?,NOW(),'SENDING',?,?,?,NOW(),?,?,'WHATSAPP',?)
                    ON CONFLICT (conversation_id,source_message_id) WHERE role='AI' AND source_message_id IS NOT NULL DO NOTHING
                    """, reserved.sellerId(), reserved.conversationId(), reserved.messageId(), reserved.customerReply(),
                    cmd.sourceMessageId(), intent, intent.toString(),
                    reserved.classification().generationOutcome(), reserved.classification().failureCategory(),
                    cmd.expectedAiEpoch()) == 1;
        });
        return Boolean.TRUE.equals(inserted);
    }

    private WhatsAppDispatchResult executeReservedProviderSend(ReservedWhatsAppReply reserved) {
        boolean attempted = false;
        boolean accepted = false;
        try {
            if (currentWhatsAppReply(reserved) == null) {
                finishWhatsAppReply(reserved, new ReplyTransition("FAILED", "NOT_ATTEMPTED"));
                return new WhatsAppDispatchResult(false, null);
            }
            if (reserved.classification().degraded()) {
                log.info("event=AI_FALLBACK_SEND_STARTED channel=WHATSAPP conversation_id={} failure_category={}",
                        reserved.conversationId(), reserved.classification().failureCategory());
            }
            attempted = true;
            accepted = sendToEvolutionProvider(reserved);
            if (!accepted) {
                finishWhatsAppReply(reserved, new ReplyTransition("FAILED", "OUTCOME_UNKNOWN"));
                fallbackSendFailed(reserved);
                return new WhatsAppDispatchResult(false, null);
            }
            recordAcceptedWhatsAppReply(reserved);
            return new WhatsAppDispatchResult(true, null);
        } catch (RuntimeException failure) {
            return handleProviderSendFailure(reserved, attempted, accepted, failure);
        }
    }

    private boolean sendToEvolutionProvider(ReservedWhatsAppReply reserved) {
        WhatsAppReplyCommand cmd = reserved.command();
        String remoteJid = reserved.remoteJid();
        if (cmd.attachments() != null && !cmd.attachments().isEmpty()) {
            return sendOrderedProductMedia(reserved, remoteJid);
        }
        if (StringUtils.hasText(cmd.mediaUrl())) {
            return evolutionApiService.sendMediaMessage(
                    reserved.sellerId(), remoteJid, cmd.mediaUrl().trim(), cmd.mediaType(), reserved.customerReply());
        }
        return evolutionApiService.sendTextMessageOnce(reserved.sellerId(), remoteJid, reserved.customerReply());
    }

    private boolean sendOrderedProductMedia(ReservedWhatsAppReply reserved, String remoteJid) {
        var result = com.smarttijara.product.ProductChannelMediaFanout.send(reserved.command().attachments(),
                new com.smarttijara.product.ProductChannelMediaFanout.Transport() {
                    @Override
                    public boolean sendText() {
                        return evolutionApiService.sendTextMessageOnce(
                                reserved.sellerId(), remoteJid, reserved.customerReply());
                    }

                    @Override
                    public boolean sendAsset(com.smarttijara.product.OutboundProductMedia asset) {
                        if (!com.smarttijara.webhook.CloudinaryDeliveryGuard.permitted(asset.url(), asset.mediaType())) {
                            return false;
                        }
                        String kind = "video".equals(asset.mediaType()) ? "video" : "image";
                        return evolutionApiService.sendMediaMessage(
                                reserved.sellerId(), remoteJid, asset.url(), kind, "");
                    }
                });
        persistFanout(reserved, result);
        return result.textSent();
    }

    private void persistFanout(ReservedWhatsAppReply reserved, com.smarttijara.product.ProductChannelMediaFanout.Result result) {
        var media = persistence.adapters().media;
        if (media == null) {
            return;
        }
        for (var step : result.assets()) {
            media.attachPrepared(new PreparedAttachmentSpec(
                    reserved.sellerId(),
                    reserved.conversationId(),
                    reserved.messageId(),
                    step.asset(),
                    step.sent() ? "READY" : "FAILED"));
        }
    }

    private void recordAcceptedWhatsAppReply(ReservedWhatsAppReply reserved) {
        finishWhatsAppReply(reserved, new ReplyTransition("SENT", null));
        if (!reserved.classification().degraded()) {
            persistence.adapters().whatsAppPurchases.summarySent(
                    reserved.sellerId(), reserved.conversationId(), reserved.customerReply());
        }
        AiReplyMetadata meta = reserved.classification().legacy() ? AiReplyMetadata.LEGACY : reserved.classification();
        historySync.recordAiReply(new AiReplyHistoryEntry(
                reserved.sellerId(), reserved.phone(), reserved.customerReply(), meta, reserved.messageId()));
    }

    private WhatsAppDispatchResult handleProviderSendFailure(
            ReservedWhatsAppReply reserved, boolean attempted, boolean accepted, RuntimeException failure) {
        String failureReason = accepted ? "ACCEPTED_HISTORY_FAILED" : (attempted ? "OUTCOME_UNKNOWN" : "NOT_ATTEMPTED");
        finishWhatsAppReply(reserved, new ReplyTransition(accepted ? "SENT" : "FAILED", failureReason));
        if (!accepted) {
            fallbackSendFailed(reserved);
            return new WhatsAppDispatchResult(false, failure);
        }
        return new WhatsAppDispatchResult(false, new ResponseStatusException(
                HttpStatus.INTERNAL_SERVER_ERROR, "WHATSAPP_REPLY_ACCEPTED_HISTORY_FAILED", failure));
    }

    private boolean finalizeDispatchResult(ReservedWhatsAppReply reserved, WhatsAppDispatchResult result) {
        if (result == null) {
            return false;
        }
        if (result.failure() != null) {
            throw result.failure();
        }
        if (result.accepted()) {
            var metrics = persistence.adapters().replyMetrics;
            if (metrics != null) {
                metrics.sent("WHATSAPP", reserved.classification());
            }
            if (reserved.classification().degraded()) {
                log.info("event=AI_FALLBACK_SEND_SUCCEEDED channel=WHATSAPP conversation_id={} failure_category={} result=PROVIDER_ACCEPTED",
                        reserved.conversationId(), reserved.classification().failureCategory());
            }
        }
        return result.accepted();
    }

    private Conversation currentWhatsAppReply(ReservedWhatsAppReply reserved) {
        WhatsAppReplyCommand cmd = reserved.command();
        Conversation conversation = persistence.conversations()
                .lockBySellerIdAndId(reserved.sellerId(), reserved.conversationId())
                .orElse(null);
        if (!isMatchingWhatsAppChannelAndPhone(conversation, reserved)) {
            return null;
        }
        if (!isReplyEligibleStatus(conversation, cmd)) {
            return null;
        }
        if (!matchesEpochAndPurchaseContext(reserved, cmd)) {
            return null;
        }
        persistence.requireWhatsAppAvailable(reserved.sellerId());
        return conversation;
    }

    private static boolean isMatchingWhatsAppChannelAndPhone(Conversation conversation, ReservedWhatsAppReply reserved) {
        if (conversation == null || !"WHATSAPP".equals(conversation.getChannel())) {
            return false;
        }
        return reserved.phone().equals(conversation.getCustomerPhone());
    }

    private static boolean isReplyEligibleStatus(Conversation conversation, WhatsAppReplyCommand cmd) {
        String status = conversation.getStatus();
        if (MessageClassifier.isAiManagedStatus(status)) {
            return true;
        }
        return cmd.escalationNotice() && MessageClassifier.REQUIRES_ATTENTION.equals(status);
    }

    private boolean matchesEpochAndPurchaseContext(ReservedWhatsAppReply reserved, WhatsAppReplyCommand cmd) {
        if (cmd.expectedAiEpoch() != persistence.whatsAppAiEpoch(reserved.sellerId(), reserved.conversationId())) {
            return false;
        }
        return persistence.adapters().whatsAppPurchases.replyCurrent(
                reserved.sellerId(), reserved.conversationId(), cmd.sourceMessageId());
    }

    private void finishWhatsAppReply(ReservedWhatsAppReply reserved, ReplyTransition transition) {
        int changed = persistence.adapters().outboundJdbc.update("""
                UPDATE conversation_messages SET delivery_status=?,delivery_failure_reason=?,ai_updated_at=NOW()
                WHERE seller_id=? AND conversation_id=? AND provider_message_id=? AND channel='WHATSAPP'
                    AND delivery_status IN ('SENDING','SENT')
                """, transition.status(), transition.reason(), reserved.sellerId(), reserved.conversationId(), reserved.messageId());
        if (changed != 1) {
            throw new IllegalStateException("WhatsApp outbound transition unavailable.");
        }
    }

    private void fallbackSendFailed(ReservedWhatsAppReply reserved) {
        AiReplyMetadata metadata = reserved.classification();
        if (metadata.degraded()) {
            log.info("event=AI_FALLBACK_SEND_FAILED channel=WHATSAPP conversation_id={} failure_category={}",
                    reserved.conversationId(), metadata.failureCategory());
        }
        var metrics = persistence.adapters().replyMetrics;
        if (metrics != null) {
            metrics.failed("WHATSAPP", metadata);
        }
    }
}
