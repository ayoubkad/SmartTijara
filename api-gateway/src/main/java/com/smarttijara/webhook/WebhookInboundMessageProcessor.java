package com.smarttijara.webhook;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.conversation.ConversationHistoryService;
import com.smarttijara.conversation.ConversationService;
import com.smarttijara.conversation.MessageClassifier;
import com.smarttijara.notification.SellerNotificationDTOs.UrgentEscalationAlert;
import com.smarttijara.notification.SellerNotificationService;
import com.smarttijara.webhook.WebhookMediaExtractor.MediaMessageInfo;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/** Deduplicates, locks, records, and routes inbound/outgoing WhatsApp messages from Evolution webhooks. */
@Component
@RequiredArgsConstructor
@Slf4j
class WebhookInboundMessageProcessor {
    private static final Duration WEBHOOK_IDEMPOTENCE_TTL = Duration.ofHours(24);
    private static final Duration WEBHOOK_PROCESSING_TTL = Duration.ofMinutes(5);
    private static final RedisScript<Long> RELEASE_PROCESSING_LOCK_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('GET', KEYS[1]) == ARGV[1] then return redis.call('DEL', KEYS[1]) end return 0",
            Long.class);

    private final ConversationService conversationService;
    private final ConversationHistoryService conversationHistoryService;
    private final WhatsAppOnboardingSupport onboardingSupport;
    private final ObjectMapper objectMapper;
    private SellerNotificationService sellerNotificationService;

    @Autowired(required = false)
    public void setSellerNotificationService(SellerNotificationService sellerNotificationService) {
        this.sellerNotificationService = sellerNotificationService;
    }

    record InboundBatch(UUID sellerId, EvolutionWebhookPayload payload, JsonNode rawWebhookNode, Instant sourceReceivedAt) {}

    private record SingleMessageEnvelope(
            UUID sellerId,
            EvolutionWebhookPayload.WebhookMessage webhookMessage,
            Map<String, JsonNode> rawWebhookMessagesById,
            Instant sourceReceivedAt) {}

    private record InboundContext(
            UUID sellerId,
            String rawMessageId,
            String effectiveMessageId,
            String senderPhone,
            String remoteJid,
            boolean fromMe,
            EvolutionWebhookPayload.WebhookMessage webhookMessage,
            JsonNode rawWebhookMessage,
            Instant sourceReceivedAt) {}

    private record ProcessingKeys(String processedKey, String processingKey, String processingToken) {}

    private record InboundRoutingSpec(
            InboundContext ctx, String customerName, String messageText, String conversationStatus) {}

    private record DispatchSpec(
            InboundContext ctx, Map<String, String> streamData, String classificationText, boolean whatsappAiEnabled) {}

    void processMessagesUpsert(InboundBatch batch) {
        log.info("🔍 DEBUG WEBHOOK: Processing messages.upsert for sellerId={}", batch.sellerId());
        List<EvolutionWebhookPayload.WebhookMessage> messages =
                EvolutionWebhookParser.extractMessages(batch.payload(), objectMapper);
        Map<String, JsonNode> rawWebhookMessagesById =
                EvolutionWebhookParser.buildRawWebhookMessagesById(batch.rawWebhookNode());
        for (EvolutionWebhookPayload.WebhookMessage webhookMessage : messages) {
            processSingleMessage(new SingleMessageEnvelope(
                    batch.sellerId(), webhookMessage, rawWebhookMessagesById, batch.sourceReceivedAt()));
        }
    }

    private void processSingleMessage(SingleMessageEnvelope envelope) {
        EvolutionWebhookPayload.WebhookMessage webhookMessage = envelope.webhookMessage();
        if (webhookMessage == null || webhookMessage.key() == null) {
            return;
        }
        String messageId = webhookMessage.key().id();
        String remoteJid = webhookMessage.key().remoteJid();
        if (EvolutionWebhookParser.isGroupOrBlankJid(remoteJid)) {
            log.debug("🔍 DEBUG WEBHOOK: Skipping invalid or group message remoteJid={} messageId={}",
                    EvolutionWebhookParser.logSafe(remoteJid), EvolutionWebhookParser.logSafe(messageId));
            return;
        }
        String senderPhone = EvolutionWebhookParser.extractSenderPhone(remoteJid);
        log.info("🔍 DEBUG WEBHOOK: Processing messageId={} from={}",
                EvolutionWebhookParser.logSafe(messageId),
                EvolutionWebhookParser.logSafe(EvolutionWebhookParser.maskPhone(senderPhone)));
        boolean fromMe = Boolean.TRUE.equals(webhookMessage.key().fromMe());
        String effectiveMessageId = StringUtils.hasText(messageId) ? messageId : UUID.randomUUID().toString();
        JsonNode rawWebhookMessage = EvolutionWebhookParser.resolveRawWebhookMessage(
                effectiveMessageId, envelope.rawWebhookMessagesById());
        InboundContext ctx = new InboundContext(
                envelope.sellerId(), messageId, effectiveMessageId, senderPhone, remoteJid,
                fromMe, webhookMessage, rawWebhookMessage, envelope.sourceReceivedAt());
        if (!fromMe && isDuplicateInboundMessage(ctx)) {
            return;
        }
        acquireAndProcessMessage(ctx);
    }

    private boolean isDuplicateInboundMessage(InboundContext ctx) {
        if (!StringUtils.hasText(ctx.rawMessageId())) {
            return false;
        }
        String dedupKey = "smarttijara:dedup:msg:" + ctx.sellerId() + ":" + ctx.rawMessageId();
        try {
            Boolean isNewMessage = onboardingSupport.redis().opsForValue().setIfAbsent(dedupKey, "1", Duration.ofMinutes(10));
            if (Boolean.FALSE.equals(isNewMessage)) {
                log.debug("⏩ [Deduplication] Dropping duplicate WhatsApp message sellerId={}, messageId={}",
                        ctx.sellerId(), EvolutionWebhookParser.logSafe(ctx.rawMessageId()));
                return true;
            }
        } catch (Exception e) {
            log.warn("⚠️ [Deduplication Fail-Open] Redis error during deduplication check for sellerId={}, messageId={}: {}. Proceeding with processing.",
                    ctx.sellerId(), EvolutionWebhookParser.logSafe(ctx.rawMessageId()), e.getMessage());
        }
        return false;
    }

    private void acquireAndProcessMessage(InboundContext ctx) {
        String scope = EvolutionWebhookParser.webhookMessageScope(ctx.sellerId(), ctx.effectiveMessageId());
        ProcessingKeys keys = new ProcessingKeys(
                "smarttijara:webhook:processed:" + scope,
                "smarttijara:webhook:processing:" + scope,
                UUID.randomUUID().toString());
        if (Boolean.TRUE.equals(onboardingSupport.redis().hasKey(keys.processedKey()))) {
            log.debug("🔍 DEBUG WEBHOOK: Message already processed messageId={}",
                    EvolutionWebhookParser.logSafe(ctx.effectiveMessageId()));
            return;
        }
        try {
            if (!Boolean.TRUE.equals(onboardingSupport.redis().opsForValue()
                    .setIfAbsent(keys.processingKey(), keys.processingToken(), WEBHOOK_PROCESSING_TTL))) {
                return;
            }
            try {
                if (ctx.fromMe()) {
                    handleOutgoingMerchantMessage(ctx, keys);
                } else {
                    handleInboundCustomerMessage(ctx, keys);
                }
            } finally {
                releaseProcessingLock(keys);
            }
        } catch (Exception exception) {
            log.error("🔍 DEBUG WEBHOOK: Exception during processing for messageId={} sellerId={} error={}",
                    EvolutionWebhookParser.logSafe(ctx.effectiveMessageId()),
                    ctx.sellerId(),
                    EvolutionWebhookParser.logSafe(exception.getMessage()));
        }
    }

    private void handleOutgoingMerchantMessage(InboundContext ctx, ProcessingKeys keys) {
        String merchantMessage = resolveOutgoingMerchantText(ctx);
        if (!StringUtils.hasText(merchantMessage)) {
            log.debug("🔍 DEBUG WEBHOOK: Skipping outgoing message without content messageId={}",
                    EvolutionWebhookParser.logSafe(ctx.rawMessageId()));
            return;
        }
        conversationService.recordMerchantReply(ctx.sellerId(), ctx.senderPhone(), merchantMessage);
        onboardingSupport.invalidateDashboardOverviewCache(ctx.sellerId());
        onboardingSupport.redis().opsForValue().set(keys.processedKey(), "1", WEBHOOK_IDEMPOTENCE_TTL);
    }

    private static String resolveOutgoingMerchantText(InboundContext ctx) {
        EvolutionWebhookPayload.MessageContent content = ctx.webhookMessage().message();
        String text = EvolutionWebhookParser.extractMessageText(content);
        if (StringUtils.hasText(text)) {
            return text;
        }
        MediaMessageInfo media = WebhookMediaExtractor.extractMediaMessage(content, ctx.rawWebhookMessage());
        if (media == null) {
            return null;
        }
        return "image".equals(media.messageType()) ? "Image message" : "Audio message";
    }

    private void handleInboundCustomerMessage(InboundContext ctx, ProcessingKeys keys) {
        Map<String, String> streamData = initializeInboundStreamData(ctx);
        String messageTextForClassification = populateInboundContent(ctx, streamData);
        if (messageTextForClassification == null) {
            return;
        }
        boolean whatsappAiEnabled = onboardingSupport.isWhatsAppAiEnabled(ctx.sellerId());
        String conversationStatus = whatsappAiEnabled
                ? MessageClassifier.classify(messageTextForClassification)
                : MessageClassifier.HUMAN_TAKEN;
        streamData.put("conversationStatus", conversationStatus);
        streamData.put("priorityDelta", String.valueOf(MessageClassifier.priorityDelta(conversationStatus)));

        var routingSpec = new InboundRoutingSpec(
                ctx, streamData.get("customerName"), messageTextForClassification, conversationStatus);
        var inboundRouting = recordInboundRouting(routingSpec);
        streamData.put("conversationId", inboundRouting.conversationId().toString());
        streamData.put("aiEpoch", Long.toString(inboundRouting.aiEpoch()));
        maybeNotifyInboundEscalation(routingSpec, inboundRouting.conversationId());
        dispatchAndReopen(new DispatchSpec(ctx, streamData, messageTextForClassification, whatsappAiEnabled));
        onboardingSupport.redis().opsForValue().set(keys.processedKey(), "1", WEBHOOK_IDEMPOTENCE_TTL);
    }

    private void maybeNotifyInboundEscalation(InboundRoutingSpec spec, UUID conversationId) {
        if (sellerNotificationService == null || !MessageClassifier.REQUIRES_ATTENTION.equals(spec.conversationStatus())) {
            return;
        }
        sellerNotificationService.recordUrgentEscalation(new UrgentEscalationAlert(
                spec.ctx().sellerId(), conversationId, spec.customerName(), spec.ctx().senderPhone(),
                "WHATSAPP", "TAKEOVER", spec.messageText()));
    }

    private static Map<String, String> initializeInboundStreamData(InboundContext ctx) {
        Map<String, String> streamData = new HashMap<>();
        streamData.put("messageId", ctx.effectiveMessageId());
        streamData.put("sellerId", ctx.sellerId().toString());
        streamData.put("senderPhone", ctx.senderPhone());
        streamData.put("remoteJid", ctx.remoteJid());
        String pushName = ctx.webhookMessage().pushName();
        streamData.put("customerName", StringUtils.hasText(pushName) ? pushName.trim() : "");
        return streamData;
    }

    private String populateInboundContent(InboundContext ctx, Map<String, String> streamData) {
        EvolutionWebhookPayload.MessageContent msgContent = ctx.webhookMessage().message();
        MediaMessageInfo media = WebhookMediaExtractor.extractMediaMessage(msgContent, ctx.rawWebhookMessage());
        if (media != null) {
            WebhookMediaExtractor.populateMediaStreamFields(streamData, media, ctx.rawWebhookMessage());
            String classificationText = "image".equals(media.messageType()) ? "Image message" : "Audio message";
            streamData.put("lastMessage", classificationText);
            log.debug("Publishing media message to chat:events type={} messageId={}",
                    EvolutionWebhookParser.logSafe(media.messageType()),
                    EvolutionWebhookParser.logSafe(ctx.effectiveMessageId()));
            return classificationText;
        }
        String messageText = EvolutionWebhookParser.extractMessageText(msgContent);
        if (!StringUtils.hasText(messageText)) {
            log.debug("Skipping empty or unsupported message sellerId={} messageId={}",
                    ctx.sellerId(), EvolutionWebhookParser.logSafe(ctx.effectiveMessageId()));
            return null;
        }
        streamData.put("messageType", "text");
        streamData.put("messageText", messageText);
        streamData.put("lastMessage", messageText);
        log.info("🔍 DEBUG WEBHOOK: Publishing text message to chat:events for messageId={} (text length={})",
                EvolutionWebhookParser.logSafe(ctx.effectiveMessageId()), messageText.length());
        return messageText;
    }

    private ConversationHistoryService.InboundRouting recordInboundRouting(InboundRoutingSpec spec) {
        InboundContext ctx = spec.ctx();
        Instant sourceOccurredAt = EvolutionWebhookParser.sourceOccurredAt(ctx.rawWebhookMessage());
        if (ctx.sourceReceivedAt() != null) {
            return conversationHistoryService.recordIncomingMessage(ctx.sellerId(), ctx.senderPhone(),
                    spec.customerName(), spec.messageText(), spec.conversationStatus(), ctx.effectiveMessageId(),
                    sourceOccurredAt, ctx.sourceReceivedAt());
        }
        if (sourceOccurredAt == null) {
            return conversationHistoryService.recordIncomingMessage(ctx.sellerId(), ctx.senderPhone(),
                    spec.customerName(), spec.messageText(), spec.conversationStatus(), ctx.effectiveMessageId());
        }
        return conversationHistoryService.recordIncomingMessage(ctx.sellerId(), ctx.senderPhone(),
                spec.customerName(), spec.messageText(), spec.conversationStatus(), ctx.effectiveMessageId(), sourceOccurredAt);
    }

    private void dispatchAndReopen(DispatchSpec spec) {
        InboundContext ctx = spec.ctx();
        if (spec.whatsappAiEnabled()) {
            onboardingSupport.redis().opsForStream().add("chat:events", spec.streamData());
        } else {
            log.info("event=WHATSAPP_AI_DISABLED_SKIPPED channel=WHATSAPP sellerId={} conversationId={}",
                    ctx.sellerId(), spec.streamData().get("conversationId"));
        }
        onboardingSupport.invalidateDashboardOverviewCache(ctx.sellerId());
        try {
            conversationService.reopenIfResolved(
                    ctx.sellerId(), ctx.senderPhone(), spec.streamData().get("conversationStatus"),
                    spec.classificationText(), ctx.effectiveMessageId());
        } catch (Exception exception) {
            log.error("Failed to reopen conversation if resolved sellerId={} phone={} error={}",
                    ctx.sellerId(),
                    EvolutionWebhookParser.maskPhone(ctx.senderPhone()),
                    EvolutionWebhookParser.logSafe(exception.getMessage()));
        }
    }

    private void releaseProcessingLock(ProcessingKeys keys) {
        try {
            onboardingSupport.redis().execute(
                    RELEASE_PROCESSING_LOCK_SCRIPT, List.of(keys.processingKey()), keys.processingToken());
        } catch (Exception ignored) {
            log.warn("Failed to release webhook processing lease");
        }
    }
}
