package com.smarttijara.webhook;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.common.CustomerMessageSanitizer;
import com.smarttijara.common.LogSanitizer;
import com.smarttijara.common.PhoneNormalizer;
import com.smarttijara.conversation.AiReplyMetadata;
import com.smarttijara.conversation.ConversationAiTurnService;
import com.smarttijara.conversation.ConversationHistoryService;
import com.smarttijara.conversation.ConversationService;
import com.smarttijara.conversation.FailedAgentReplyService;
import com.smarttijara.product.OutboundProductMedia;
import com.smarttijara.product.ProductMediaCatalog;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

@Slf4j(topic = "com.smarttijara.webhook.InternalChatController")
final class InternalChatDispatchService {
    private final ConversationService conversationService;
    private final FailedAgentReplyService failedAgentReplyService;
    private final StringRedisTemplate redisTemplate;
    private final ThreadPoolTaskExecutor aiCallExecutor;
    private final ConversationAiTurnService providerAiTurns;
    private final ProductMediaCatalog productMediaCatalog;

    record DispatchDependencies(
            ConversationService conversationService,
            FailedAgentReplyService failedAgentReplyService,
            StringRedisTemplate redisTemplate,
            ThreadPoolTaskExecutor aiCallExecutor,
            ConversationAiTurnService providerAiTurns,
            ProductMediaCatalog productMediaCatalog) {}

    InternalChatDispatchService(
            ConversationService conversationService,
            FailedAgentReplyService failedAgentReplyService,
            StringRedisTemplate redisTemplate,
            ThreadPoolTaskExecutor aiCallExecutor,
            ConversationAiTurnService providerAiTurns) {
        this(new DispatchDependencies(
                conversationService, failedAgentReplyService, redisTemplate, aiCallExecutor, providerAiTurns, null));
    }

    InternalChatDispatchService(DispatchDependencies deps) {
        this.conversationService = deps.conversationService();
        this.failedAgentReplyService = deps.failedAgentReplyService();
        this.redisTemplate = deps.redisTemplate();
        this.aiCallExecutor = deps.aiCallExecutor();
        this.providerAiTurns = deps.providerAiTurns();
        this.productMediaCatalog = deps.productMediaCatalog();
    }

    private record DispatchContext(
            InternalChatController.SendReplyRequest request,
            AiReplyMetadata metadata,
            String sourceMessageId,
            String customerReply
    ) {}

    private record InstagramTurnSelection(boolean image, boolean invalidImage) {}

    private record InstagramTurnResult(String outcome, InstagramTurnSelection selection) {}

    private record DedupLockSpec(String key, Duration ttl, boolean degraded) {}

    private record RequiredTextCheck(String value, String message) {}

    private record LoggedMessageInput(
            InternalChatController.LogMessageRequest request,
            String normalizedPhone,
            String role,
            String content
    ) {}

    ResponseEntity<?> sendReply(InternalChatController.SendReplyRequest request) {
        AiReplyMetadata metadata = AiReplyMetadata.from(request.generationOutcome(), request.failureCategory());
        validateDegradedReply(request, metadata);
        if ("INSTAGRAM".equals(request.channel())) {
            return dispatchInstagramReply(request, metadata);
        }
        return dispatchWhatsAppReply(request, metadata);
    }

    private static void validateDegradedReply(
            InternalChatController.SendReplyRequest request, AiReplyMetadata metadata) {
        if (!metadata.degraded()) return;
        if (Boolean.TRUE.equals(request.escalationNotice())) {
            throw badRequest("Invalid degraded reply request.");
        }
        assertNoDegradedMediaOrReferences(request);
    }

    private static void assertNoDegradedMediaOrReferences(InternalChatController.SendReplyRequest request) {
        if (hasDisallowedDegradedReferences(request) || hasDisallowedDegradedMedia(request)) {
            throw badRequest("Invalid degraded reply request.");
        }
    }

    private static boolean hasDisallowedDegradedReferences(InternalChatController.SendReplyRequest request) {
        return request.productId() != null || request.orderId() != null;
    }

    private static boolean hasDisallowedDegradedMedia(InternalChatController.SendReplyRequest request) {
        if (isHybridMedia(request)) {
            return true;
        }
        return StringUtils.hasText(request.mediaUrl()) || StringUtils.hasText(request.mediaType());
    }

    private ResponseEntity<?> dispatchInstagramReply(
            InternalChatController.SendReplyRequest request, AiReplyMetadata metadata) {
        validateInstagramReplyRequest(request);
        if (isHybridMedia(request)) {
            return dispatchHybridInstagram(request, metadata);
        }
        boolean image = hasImagePayload(request);
        boolean invalidImage = image && !isValidInstagramImagePayload(request);
        var selection = new InstagramTurnSelection(image, invalidImage);
        String outcome = executeInstagramTurn(request, metadata, selection);
        return buildInstagramResponse(request, new InstagramTurnResult(outcome, selection));
    }

    private void validateInstagramReplyRequest(InternalChatController.SendReplyRequest request) {
        assertInstagramCorrelationIds(request);
        assertNoWhatsAppFieldsOnInstagram(request);
        if (providerAiTurns == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "AI_PROVIDER_UNAVAILABLE");
        }
    }

    private static void assertInstagramCorrelationIds(InternalChatController.SendReplyRequest request) {
        if (request.conversationId() == null || request.requestId() == null) {
            throw badRequest("Invalid provider reply request.");
        }
        if (!StringUtils.hasText(request.sourceMessageId())) {
            throw badRequest("Invalid provider reply request.");
        }
    }

    private static void assertNoWhatsAppFieldsOnInstagram(InternalChatController.SendReplyRequest request) {
        if (StringUtils.hasText(request.phone()) || Boolean.TRUE.equals(request.escalationNotice())) {
            throw badRequest("Invalid provider reply request.");
        }
        if (request.aiEpoch() != null) {
            throw badRequest("Invalid provider reply request.");
        }
    }

    private static boolean hasImagePayload(InternalChatController.SendReplyRequest request) {
        if (request.productId() != null) return true;
        return StringUtils.hasText(request.mediaUrl()) || StringUtils.hasText(request.mediaType());
    }

    private static boolean isValidInstagramImagePayload(InternalChatController.SendReplyRequest request) {
        if (request.productId() == null || !StringUtils.hasText(request.mediaUrl())) return false;
        return "image".equals(request.mediaType()) && request.orderId() == null;
    }

    private String executeInstagramTurn(
            InternalChatController.SendReplyRequest request,
            AiReplyMetadata metadata,
            InstagramTurnSelection selection) {
        if (selection.invalidImage()) {
            return providerAiTurns.rejectProductImage(
                    request.sellerId(), request.conversationId(), request.sourceMessageId(), request.requestId());
        }
        if (selection.image()) {
            return providerAiTurns.sendProductImage(
                    request.sellerId(), request.conversationId(), request.sourceMessageId(),
                    request.requestId(), request.productId(), request.mediaUrl(), metadata);
        }
        if (request.orderId() != null) {
            return providerAiTurns.sendOrderReceipt(
                    request.sellerId(), request.conversationId(), request.sourceMessageId(),
                    request.requestId(), request.orderId(), request.agentReply(), metadata);
        }
        return dispatchInstagramTextReply(request, metadata);
    }

    private String dispatchInstagramTextReply(
            InternalChatController.SendReplyRequest request, AiReplyMetadata metadata) {
        String sanitized = CustomerMessageSanitizer.forCustomer(request.agentReply());
        if (metadata.legacy()) {
            providerAiTurns.sendReply(
                    request.sellerId(), request.conversationId(), request.sourceMessageId(),
                    request.requestId(), sanitized);
            return "UNKNOWN";
        }
        return providerAiTurns.sendReply(
                request.sellerId(), request.conversationId(), request.sourceMessageId(),
                request.requestId(), sanitized, metadata);
    }

    private ResponseEntity<?> buildInstagramResponse(
            InternalChatController.SendReplyRequest request, InstagramTurnResult turn) {
        String outcome = turn.outcome();
        boolean image = turn.selection().image();
        if (image && "NOT_ATTEMPTED".equals(outcome)) {
            return buildInstagramRejectedImageResponse(request, outcome);
        }
        if (image && "SENT".equals(outcome)) {
            return buildInstagramSentImageResponse(request, outcome);
        }
        return ResponseEntity.ok().header("X-SmartTijara-Reply-Outcome", outcome).build();
    }

    private ResponseEntity<?> buildInstagramRejectedImageResponse(
            InternalChatController.SendReplyRequest request, String outcome) {
        return ResponseEntity.ok().header("X-SmartTijara-Reply-Outcome", outcome)
                .body(Map.of("dispatch", new InternalChatController.ImageNonAttempt(
                        outcome, "INSTAGRAM", request.sellerId(), request.conversationId(),
                        request.sourceMessageId(), request.requestId(), "PRODUCT_IMAGE",
                        request.productId(), request.mediaUrl(), request.mediaType(),
                        "MEDIA_PRE_SEND_REJECTED")));
    }

    private ResponseEntity<?> buildInstagramSentImageResponse(
            InternalChatController.SendReplyRequest request, String outcome) {
        String content = providerAiTurns.deliveredContent(
                request.sellerId(), request.conversationId(), request.sourceMessageId(), request.requestId());
        return ResponseEntity.ok().header("X-SmartTijara-Reply-Outcome", outcome)
                .header("X-SmartTijara-Reply-Media-Type", "image")
                .body(Map.of("delivery", Map.of("messageType", "image", "content", content == null ? "" : content)));
    }

    private ResponseEntity<?> dispatchWhatsAppReply(
            InternalChatController.SendReplyRequest request, AiReplyMetadata metadata) {
        String sourceMsgId = request.resolvedSourceMessageId();
        var ctx = new DispatchContext(request, metadata, sourceMsgId,
                CustomerMessageSanitizer.forCustomer(request.agentReply()));
        validateWhatsAppReplyRequest(ctx);
        conversationService.requireWhatsAppAvailable(request.sellerId());
        log.info("📩 Internal request to send reply: sellerId={}, phone={}",
                request.sellerId(), LogSanitizer.maskPhone(request.phone()));
        ResponseEntity<?> skipped = reserveReplyDeduplication(ctx);
        if (skipped != null) return skipped;
        return enqueueWhatsAppAsyncDispatch(ctx);
    }

    private static void validateWhatsAppReplyRequest(DispatchContext ctx) {
        var request = ctx.request();
        assertWhatsAppChannelAndPhone(request);
        assertWhatsAppConversationTarget(ctx);
        assertValidAiEpoch(request);
        if (isHybridMedia(request)) {
            return;
        }
        if (request.productId() != null || request.orderId() != null) {
            throw badRequest("Invalid WhatsApp reply request.");
        }
    }

    private static void assertWhatsAppChannelAndPhone(InternalChatController.SendReplyRequest request) {
        if (StringUtils.hasText(request.channel()) && !"WHATSAPP".equals(request.channel())) {
            throw badRequest("Invalid WhatsApp reply request.");
        }
        if (!StringUtils.hasText(request.phone())) {
            throw badRequest("Invalid WhatsApp reply request.");
        }
    }

    private static void assertWhatsAppConversationTarget(DispatchContext ctx) {
        var request = ctx.request();
        if (request.requestId() != null || request.conversationId() == null) {
            throw badRequest("Invalid WhatsApp reply request.");
        }
        if (!StringUtils.hasText(ctx.sourceMessageId())) {
            throw badRequest("Invalid WhatsApp reply request.");
        }
    }

    private static void assertValidAiEpoch(InternalChatController.SendReplyRequest request) {
        Long aiEpoch = request.aiEpoch();
        if (aiEpoch == null || aiEpoch < 0) {
            throw badRequest("Invalid WhatsApp reply request.");
        }
    }

    private ResponseEntity<?> reserveReplyDeduplication(DispatchContext ctx) {
        if (!StringUtils.hasText(ctx.sourceMessageId())) return null;
        String dedupReplyKey = "smarttijara:dedup:reply:" + ctx.request().sellerId() + ":" + ctx.sourceMessageId();
        Duration ttl = ctx.metadata().degraded() ? Duration.ofDays(30) : Duration.ofSeconds(60);
        var lockSpec = new DedupLockSpec(dedupReplyKey, ttl, ctx.metadata().degraded());
        try {
            Boolean isNewReply = acquireReplyDedupLock(lockSpec);
            if (Boolean.FALSE.equals(isNewReply)) {
                log.info("⏩ [Reply Deduplication] Skipping duplicate outgoing reply dispatch sellerId={}, phone={}, sourceMessageId={}",
                        ctx.request().sellerId(), LogSanitizer.maskPhone(ctx.request().phone()), ctx.sourceMessageId());
                return ResponseEntity.ok().header("X-SmartTijara-Reply-Outcome", "SKIPPED").build();
            }
            return null;
        } catch (Exception e) {
            handleDedupRedisException(ctx, e);
            return null;
        }
    }

    private Boolean acquireReplyDedupLock(DedupLockSpec lockSpec) {
        Boolean isNewReply = redisTemplate.opsForValue().setIfAbsent(lockSpec.key(), "1", lockSpec.ttl());
        if (lockSpec.degraded() && isNewReply == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "DEGRADED_REPLY_RESERVATION_UNAVAILABLE");
        }
        return isNewReply;
    }

    private static void handleDedupRedisException(DispatchContext ctx, Exception error) {
        UUID sellerId = ctx.request().sellerId();
        if (ctx.metadata().degraded()) {
            log.warn("WHATSAPP_AI_REPLY_SKIPPED sellerId={} reason=DEGRADED_REPLY_RESERVATION_UNAVAILABLE", sellerId);
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "DEGRADED_REPLY_RESERVATION_UNAVAILABLE");
        }
        log.warn("⚠️ [Reply Deduplication Fail-Open] Redis error during reply deduplication check for sellerId={}, sourceMessageId={}: {}. Proceeding with dispatch.",
                sellerId, ctx.sourceMessageId(), error.getMessage());
    }

    private ResponseEntity<?> enqueueWhatsAppAsyncDispatch(DispatchContext ctx) {
        try {
            CompletableFuture.runAsync(() -> executeWhatsAppDispatchTask(ctx), aiCallExecutor);
            return ResponseEntity.ok().header("X-SmartTijara-Reply-Outcome", "QUEUED").build();
        } catch (RejectedExecutionException rejected) {
            log.warn("AI executor saturated; declining internal reply dispatch sellerId={}", ctx.request().sellerId());
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        }
    }

    private void executeWhatsAppDispatchTask(DispatchContext ctx) {
        var req = ctx.request();
        try {
            if (isHybridMedia(req)) {
                conversationService.dispatchWhatsAppAiReply(new ConversationService.WhatsAppMediaReplyRequest(
                        req.sellerId(), req.phone(), ctx.customerReply(),
                        Boolean.TRUE.equals(req.escalationNotice()),
                        req.conversationId(), req.aiEpoch(), ctx.metadata(), ctx.sourceMessageId(),
                        resolveHybridMedia(req)));
            } else {
                conversationService.dispatchWhatsAppAiReply(
                        req.sellerId(), req.phone(), ctx.customerReply(),
                        req.mediaUrl(), req.mediaType(), Boolean.TRUE.equals(req.escalationNotice()),
                        req.conversationId(), req.aiEpoch(), ctx.metadata(), ctx.sourceMessageId());
            }
        } catch (Exception dispatchError) {
            handleWhatsAppDispatchFailure(ctx, dispatchError);
        }
    }

    private void handleWhatsAppDispatchFailure(DispatchContext ctx, Exception dispatchError) {
        if (isAcceptedHistoryFailure(dispatchError)) {
            log.error("WHATSAPP_AI_REPLY_HISTORY_FAILED sellerId={} reason=PROVIDER_ALREADY_ACCEPTED",
                    ctx.request().sellerId());
            return;
        }
        log.warn("WHATSAPP_AI_REPLY_FAILED sellerId={} reason={}",
                ctx.request().sellerId(), dispatchError.getClass().getSimpleName());
        saveFailedReplySafely(ctx, dispatchError);
    }

    private static boolean isAcceptedHistoryFailure(Exception error) {
        if (!(error instanceof ResponseStatusException status)) return false;
        return "WHATSAPP_REPLY_ACCEPTED_HISTORY_FAILED".equals(status.getReason());
    }

    private void saveFailedReplySafely(DispatchContext ctx, Exception dispatchError) {
        var req = ctx.request();
        String errorName = dispatchError.getClass().getSimpleName();
        try {
            boolean escalation = Boolean.TRUE.equals(req.escalationNotice());
            if (!ctx.metadata().legacy()) {
                failedAgentReplyService.saveFailedReply(req.sellerId(), req.phone(), ctx.customerReply(),
                        errorName, escalation, req.conversationId(), req.aiEpoch(), ctx.metadata());
            } else {
                failedAgentReplyService.saveFailedReply(req.sellerId(), req.phone(), ctx.customerReply(),
                        errorName, escalation, req.conversationId(), req.aiEpoch());
            }
        } catch (Exception dlqEx) {
            log.error("WHATSAPP_AI_REPLY_DLQ_FAILED sellerId={} reason={}",
                    req.sellerId(), dlqEx.getClass().getSimpleName());
        }
    }

    static void logMessage(
            InternalChatController.LogMessageRequest request,
            ConversationHistoryService historyService,
            LiveChatDebouncer debouncer) {
        LoggedMessageInput input = prepareLogMessageInput(request);
        log.info("📩 Internal request to log message: sellerId={}, phone={}, role={}, source={}",
                request.sellerId(), LogSanitizer.maskPhone(input.normalizedPhone()), request.role(), request.source());
        historyService.recordMessage(
                request.sellerId(), input.normalizedPhone(), input.role(), input.content(),
                request.messageId().trim(), request.createdAt(), request.conversationId());
        // Problem 1: Trigger debounced AI inference for Live Chat messages
        if (shouldDebounceLiveChatMessage(input)) {
            debouncer.debounce(request);
        }
    }

    private static LoggedMessageInput prepareLogMessageInput(InternalChatController.LogMessageRequest request) {
        validateLogMessageRequest(request);
        String normalizedPhone = PhoneNormalizer.normalizeMoroccan(request.phone().trim());
        if (!StringUtils.hasText(normalizedPhone)) {
            throw badRequest("phone is required.");
        }
        String role = request.role().trim();
        String content = sanitizeLoggedContent(request);
        return new LoggedMessageInput(request, normalizedPhone, role, content);
    }

    private static boolean shouldDebounceLiveChatMessage(LoggedMessageInput input) {
        return "CUSTOMER".equalsIgnoreCase(input.role())
                && "LIVE_CHAT".equalsIgnoreCase(input.request().source());
    }

    private static String sanitizeLoggedContent(InternalChatController.LogMessageRequest request) {
        String role = request.role().trim();
        String content = request.content().trim();
        if ("AI".equalsIgnoreCase(role) || "HUMAN".equalsIgnoreCase(role)) {
            return CustomerMessageSanitizer.forCustomer(content);
        }
        return content;
    }

    static ResponseEntity<InternalChatController.GetMediaResponse> getMedia(
            InternalChatController.GetMediaRequest request,
            ObjectMapper objectMapper,
            EvolutionApiService evolutionApiService) {
        log.info("📥 Internal request to download media: sellerId={}", request.sellerId());
        JsonNode messageNode = parseMediaMessageJson(request, objectMapper);
        if (messageNode == null) {
            return ResponseEntity.badRequest().build();
        }
        EvolutionApiService.GetMediaResponse evoResp = evolutionApiService.getBase64FromMediaMessage(
                request.sellerId(), messageNode);
        return ResponseEntity.ok(new InternalChatController.GetMediaResponse(evoResp.base64(), evoResp.mimetype()));
    }

    private static JsonNode parseMediaMessageJson(
            InternalChatController.GetMediaRequest request, ObjectMapper objectMapper) {
        if (request.messageJson() == null || request.messageJson().isBlank()) {
            log.warn("Missing messageJson in get-media request for sellerId={}", request.sellerId());
            return null;
        }
        try {
            return objectMapper.readTree(request.messageJson());
        } catch (JsonProcessingException e) {
            log.warn("Invalid messageJson for sellerId={}: {}", request.sellerId(), LogSanitizer.sanitize(e.getMessage()));
            return null;
        }
    }

    private static void validateLogMessageRequest(InternalChatController.LogMessageRequest request) {
        String error = findLogMessageValidationError(request);
        if (error != null) {
            throw badRequest(error);
        }
    }

    private static String findLogMessageValidationError(InternalChatController.LogMessageRequest request) {
        if (request == null) return "request body is required.";
        if (request.sellerId() == null) return "sellerId is required.";
        for (var check : requiredTextChecks(request)) {
            if (!StringUtils.hasText(check.value())) return check.message();
        }
        return null;
    }

    private static java.util.List<RequiredTextCheck> requiredTextChecks(InternalChatController.LogMessageRequest request) {
        return java.util.List.of(
                new RequiredTextCheck(request.phone(), "phone is required."),
                new RequiredTextCheck(request.role(), "role is required."),
                new RequiredTextCheck(request.content(), "content is required."),
                new RequiredTextCheck(request.messageId(), "messageId is required for idempotent logging.")
        );
    }

    private static boolean isHybridMedia(InternalChatController.SendReplyRequest request) {
        String mode = request.normalizedMediaMode();
        return "COVER".equals(mode) || "GALLERY".equals(mode);
    }

    private List<OutboundProductMedia> resolveHybridMedia(InternalChatController.SendReplyRequest request) {
        if (productMediaCatalog == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "MEDIA_CATALOG_UNAVAILABLE");
        }
        return productMediaCatalog.resolve(request.sellerId(), request.normalizedMediaMode(),
                request.productId(), request.browseProductIds());
    }

    private ResponseEntity<?> dispatchHybridInstagram(
            InternalChatController.SendReplyRequest request, AiReplyMetadata metadata) {
        if (providerAiTurns == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "AI_PROVIDER_UNAVAILABLE");
        }
        String outcome = providerAiTurns.sendProductGallery(new ConversationAiTurnService.ProductGalleryReplyRequest(
                request.sellerId(), request.conversationId(), request.sourceMessageId(), request.requestId(),
                CustomerMessageSanitizer.forCustomer(request.agentReply()), metadata, resolveHybridMedia(request)));
        return ResponseEntity.ok().header("X-SmartTijara-Reply-Outcome", outcome).build();
    }

    private static ResponseStatusException badRequest(String reason) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
    }
}
