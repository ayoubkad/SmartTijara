package com.smarttijara.webhook;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.auth.PromptResponse;
import com.smarttijara.auth.SellerService;
import com.smarttijara.common.LogSanitizer;
import com.smarttijara.common.CustomerMessageSanitizer;
import com.smarttijara.common.PhoneNormalizer;
import com.smarttijara.conversation.ConversationHistoryService;
import com.smarttijara.conversation.ConversationService;
import com.smarttijara.conversation.ConversationAiTurnService;
import com.smarttijara.conversation.AiReplyMetadata;
import com.smarttijara.conversation.FailedAgentReplyService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@Slf4j
@RestController
@RequiredArgsConstructor
public class InternalChatController {

    private final EvolutionApiService evolutionApiService;
    private final ObjectMapper objectMapper;
    private final SellerService sellerService;
    private final ConversationService conversationService;
    private final ConversationHistoryService conversationHistoryService;
    private final FailedAgentReplyService failedAgentReplyService;
    private final LiveChatDebouncer liveChatDebouncer;
    private final StringRedisTemplate redisTemplate;
    
    @Qualifier("aiCallExecutor")
    private final ThreadPoolTaskExecutor aiCallExecutor;

    private ConversationAiTurnService providerAiTurns;

    @Autowired(required = false)
    public void setProviderAiTurns(ConversationAiTurnService providerAiTurns) {
        this.providerAiTurns = providerAiTurns;
    }

    public record SendReplyRequest(
            @NotNull UUID sellerId,
            @Size(max = 32) String phone,
            @NotBlank @Size(max = 8_000) String agentReply,
            @Size(max = 2_000) String mediaUrl,
            @Size(max = 64) String mediaType,
            @Size(max = 512) String sourceMessageId,
            @Size(max = 256) String clientMessageId,
            @Size(max = 20) String channel,
            UUID conversationId,
            UUID requestId,
            Boolean escalationNotice,
            @Min(0) Long aiEpoch,
            @Size(max = 20) String generationOutcome,
            @Size(max = 40) String failureCategory,
            UUID productId,
            UUID orderId
    ) {
        public SendReplyRequest(UUID sellerId, String phone, String agentReply, String mediaUrl,
                String mediaType, String sourceMessageId, String clientMessageId, String channel,
                UUID conversationId, UUID requestId, Boolean escalationNotice, Long aiEpoch,
                String generationOutcome, String failureCategory) {
            this(sellerId, phone, agentReply, mediaUrl, mediaType, sourceMessageId, clientMessageId,
                    channel, conversationId, requestId, escalationNotice, aiEpoch, generationOutcome, failureCategory, null, null);
        }
        public SendReplyRequest(UUID sellerId, String phone, String agentReply, String mediaUrl,
                String mediaType, String sourceMessageId, String clientMessageId, String channel,
                UUID conversationId, UUID requestId, Boolean escalationNotice, Long aiEpoch) {
            this(sellerId, phone, agentReply, mediaUrl, mediaType, sourceMessageId, clientMessageId,
                    channel, conversationId, requestId, escalationNotice, aiEpoch, null, null);
        }
        public SendReplyRequest(UUID sellerId, String phone, String agentReply, String mediaUrl,
                String mediaType, String sourceMessageId, String clientMessageId, String channel,
                UUID conversationId, UUID requestId, Boolean escalationNotice) {
            this(sellerId, phone, agentReply, mediaUrl, mediaType, sourceMessageId, clientMessageId,
                    channel, conversationId, requestId, escalationNotice, null);
        }
        public SendReplyRequest(UUID sellerId, String phone, String agentReply, String mediaUrl, String mediaType) {
            this(sellerId, phone, agentReply, mediaUrl, mediaType, null, null, null, null, null, null);
        }

        public SendReplyRequest(UUID sellerId, String phone, String agentReply, String mediaUrl, String mediaType, String sourceMessageId) {
            this(sellerId, phone, agentReply, mediaUrl, mediaType, sourceMessageId, null, null, null, null, null);
        }

        public SendReplyRequest(UUID sellerId, String phone, String agentReply, String mediaUrl,
                String mediaType, String sourceMessageId, String clientMessageId) {
            this(sellerId, phone, agentReply, mediaUrl, mediaType, sourceMessageId, clientMessageId,
                    null, null, null, null);
        }

        public SendReplyRequest(UUID sellerId, String phone, String agentReply, String mediaUrl,
                String mediaType, String sourceMessageId, String clientMessageId, String channel,
                UUID conversationId, UUID requestId) {
            this(sellerId, phone, agentReply, mediaUrl, mediaType, sourceMessageId, clientMessageId,
                    channel, conversationId, requestId, null);
        }

        public String resolvedSourceMessageId() {
            if (StringUtils.hasText(sourceMessageId)) {
                return sourceMessageId.trim();
            }
            if (StringUtils.hasText(clientMessageId)) {
                return clientMessageId.trim();
            }
            return null;
        }
    }

    public record GetMediaRequest(
            @NotNull UUID sellerId,
            @NotBlank @Size(max = 1_000_000) String messageJson
    ) {}

    public record GetMediaResponse(String base64, String mimetype) {}

    public record LogMessageRequest(
            @NotNull UUID sellerId,
            @NotBlank @Size(max = 32) String phone,
            @NotBlank @Size(max = 32) String role,
            @NotBlank @Size(max = 8_000) String content,
            @NotBlank @Size(max = 256) String messageId,
            Instant createdAt,
            UUID conversationId,
            @Size(max = 64) String source
    ) {}

    @PostMapping("/api/internal/chat/send-reply")
    public ResponseEntity<?> sendReply(@Valid @RequestBody SendReplyRequest request) {
        AiReplyMetadata metadata = AiReplyMetadata.from(request.generationOutcome(), request.failureCategory());
        if (metadata.degraded() && (Boolean.TRUE.equals(request.escalationNotice())
                || StringUtils.hasText(request.mediaUrl()) || StringUtils.hasText(request.mediaType())
                || request.productId() != null || request.orderId() != null))
            throw badRequest("Invalid degraded reply request.");
        if ("INSTAGRAM".equals(request.channel())) {
            if (request.conversationId() == null || request.requestId() == null
                    || !StringUtils.hasText(request.sourceMessageId())
                    || StringUtils.hasText(request.phone()) || Boolean.TRUE.equals(request.escalationNotice())
                    || request.aiEpoch() != null) {
                throw badRequest("Invalid provider reply request.");
            }
            if (providerAiTurns == null) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "AI_PROVIDER_UNAVAILABLE");
            }
            boolean image = request.productId() != null || StringUtils.hasText(request.mediaUrl()) || StringUtils.hasText(request.mediaType());
            boolean invalidImage = image && (request.productId() == null || !StringUtils.hasText(request.mediaUrl())
                    || !"image".equals(request.mediaType()) || request.orderId() != null);
            String outcome;
            if (invalidImage) {
                outcome = providerAiTurns.rejectProductImage(request.sellerId(), request.conversationId(),
                        request.sourceMessageId(), request.requestId());
            } else if (image) {
                outcome = providerAiTurns.sendProductImage(request.sellerId(), request.conversationId(), request.sourceMessageId(),
                        request.requestId(), request.productId(), request.mediaUrl(), metadata);
            } else if (request.orderId() != null) {
                outcome = providerAiTurns.sendOrderReceipt(request.sellerId(), request.conversationId(), request.sourceMessageId(),
                        request.requestId(), request.orderId(), request.agentReply(), metadata);
            } else if (metadata.legacy()) {
                providerAiTurns.sendReply(request.sellerId(), request.conversationId(), request.sourceMessageId(),
                        request.requestId(), CustomerMessageSanitizer.forCustomer(request.agentReply()));
                outcome = "UNKNOWN";
            } else {
                outcome = providerAiTurns.sendReply(request.sellerId(), request.conversationId(), request.sourceMessageId(),
                        request.requestId(), CustomerMessageSanitizer.forCustomer(request.agentReply()), metadata);
            }
            if (image && "NOT_ATTEMPTED".equals(outcome)) {
                return ResponseEntity.ok().header("X-SmartTijara-Reply-Outcome", outcome)
                        .body(java.util.Map.of("dispatch", new ImageNonAttempt(outcome, "INSTAGRAM", request.sellerId(),
                                request.conversationId(), request.sourceMessageId(), request.requestId(), "PRODUCT_IMAGE",
                                request.productId(), request.mediaUrl(), request.mediaType(), "MEDIA_PRE_SEND_REJECTED")));
            }
            if (image && "SENT".equals(outcome)) {
                String content = providerAiTurns.deliveredContent(request.sellerId(), request.conversationId(), request.sourceMessageId(), request.requestId());
                return ResponseEntity.ok().header("X-SmartTijara-Reply-Outcome", outcome)
                        .header("X-SmartTijara-Reply-Media-Type", "image")
                        .body(java.util.Map.of("delivery", java.util.Map.of("messageType", "image", "content", content == null ? "" : content)));
            }
            return ResponseEntity.ok().header("X-SmartTijara-Reply-Outcome", outcome).build();
        }
        String sourceMsgId = request.resolvedSourceMessageId();
        if ((StringUtils.hasText(request.channel()) && !"WHATSAPP".equals(request.channel()))
                || !StringUtils.hasText(request.phone()) || request.requestId() != null
                || request.conversationId() == null || request.aiEpoch() == null || request.aiEpoch() < 0
                || !StringUtils.hasText(sourceMsgId)
                || request.productId() != null || request.orderId() != null) {
            throw badRequest("Invalid WhatsApp reply request.");
        }
        conversationService.requireWhatsAppAvailable(request.sellerId());
        String customerReply = CustomerMessageSanitizer.forCustomer(request.agentReply());
        log.info("📩 Internal request to send reply: sellerId={}, phone={}",
                request.sellerId(), LogSanitizer.maskPhone(request.phone()));

        if (StringUtils.hasText(sourceMsgId)) {
            String dedupReplyKey = "smarttijara:dedup:reply:" + request.sellerId() + ":" + sourceMsgId;
            try {
                Boolean isNewReply = redisTemplate.opsForValue().setIfAbsent(dedupReplyKey, "1",
                        metadata.degraded() ? Duration.ofDays(30) : Duration.ofSeconds(60));
                if (metadata.degraded() && isNewReply == null)
                    throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "DEGRADED_REPLY_RESERVATION_UNAVAILABLE");
                if (Boolean.FALSE.equals(isNewReply)) {
                    log.info("⏩ [Reply Deduplication] Skipping duplicate outgoing reply dispatch sellerId={}, phone={}, sourceMessageId={}",
                            request.sellerId(), LogSanitizer.maskPhone(request.phone()), sourceMsgId);
                    return ResponseEntity.ok().header("X-SmartTijara-Reply-Outcome", "SKIPPED").build();
                }
            } catch (Exception e) {
                if (metadata.degraded()) {
                    log.warn("WHATSAPP_AI_REPLY_SKIPPED sellerId={} reason=DEGRADED_REPLY_RESERVATION_UNAVAILABLE", request.sellerId());
                    throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "DEGRADED_REPLY_RESERVATION_UNAVAILABLE");
                }
                log.warn("⚠️ [Reply Deduplication Fail-Open] Redis error during reply deduplication check for sellerId={}, sourceMessageId={}: {}. Proceeding with dispatch.",
                        request.sellerId(), sourceMsgId, e.getMessage());
            }
        }
        
        try {
            CompletableFuture.runAsync(() -> {
            try {
                conversationService.dispatchWhatsAppAiReply(request.sellerId(), request.phone(), customerReply,
                        request.mediaUrl(), request.mediaType(), Boolean.TRUE.equals(request.escalationNotice()),
                        request.conversationId(), request.aiEpoch(), metadata, sourceMsgId);
            } catch (Exception dispatchError) {
                if (dispatchError instanceof ResponseStatusException status
                        && "WHATSAPP_REPLY_ACCEPTED_HISTORY_FAILED".equals(status.getReason())) {
                    log.error("WHATSAPP_AI_REPLY_HISTORY_FAILED sellerId={} reason=PROVIDER_ALREADY_ACCEPTED",
                            request.sellerId());
                    return;
                }
                log.warn("WHATSAPP_AI_REPLY_FAILED sellerId={} reason={}",
                        request.sellerId(), dispatchError.getClass().getSimpleName());
                try {
                    if (!metadata.legacy()) {
                        failedAgentReplyService.saveFailedReply(request.sellerId(), request.phone(), customerReply,
                                dispatchError.getClass().getSimpleName(), Boolean.TRUE.equals(request.escalationNotice()),
                                request.conversationId(), request.aiEpoch(), metadata);
                    } else {
                        failedAgentReplyService.saveFailedReply(request.sellerId(), request.phone(), customerReply,
                                dispatchError.getClass().getSimpleName(), Boolean.TRUE.equals(request.escalationNotice()),
                                request.conversationId(), request.aiEpoch());
                    }
                } catch (Exception dlqEx) {
                    log.error("WHATSAPP_AI_REPLY_DLQ_FAILED sellerId={} reason={}",
                            request.sellerId(), dlqEx.getClass().getSimpleName());
                }
            }
            }, aiCallExecutor);
        } catch (RejectedExecutionException rejected) {
            log.warn("AI executor saturated; declining internal reply dispatch sellerId={}", request.sellerId());
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        }
        
        return ResponseEntity.ok().header("X-SmartTijara-Reply-Outcome", "QUEUED").build();
    }

    public record ImageNonAttempt(String outcome, String channel, UUID sellerId, UUID conversationId,
            String sourceMessageId, UUID requestId, String intent, UUID productId, String mediaUrl,
            String mediaType, String reason) {}

    @PostMapping("/api/internal/chat/log-message")
    public ResponseEntity<Void> logMessage(@Valid @RequestBody LogMessageRequest request) {
        validateLogMessageRequest(request);
        String normalizedPhone = PhoneNormalizer.normalizeMoroccan(request.phone().trim());
        if (!StringUtils.hasText(normalizedPhone)) {
            throw badRequest("phone is required.");
        }

        log.info("📩 Internal request to log message: sellerId={}, phone={}, role={}, source={}",
                request.sellerId(), LogSanitizer.maskPhone(normalizedPhone), request.role(), request.source());

        String role = request.role().trim();
        String content = request.content().trim();
        if ("AI".equalsIgnoreCase(role) || "HUMAN".equalsIgnoreCase(role)) {
            content = CustomerMessageSanitizer.forCustomer(content);
        }
        conversationHistoryService.recordMessage(
                request.sellerId(),
                normalizedPhone,
                role,
                content,
                request.messageId().trim(),
                request.createdAt(),
                request.conversationId()
        );

        // Problem 1: Trigger debounced AI inference for Live Chat messages
        if ("CUSTOMER".equalsIgnoreCase(role) && "LIVE_CHAT".equalsIgnoreCase(request.source())) {
            liveChatDebouncer.debounce(request);
        }

        return ResponseEntity.ok().build();
    }

    @PostMapping("/api/internal/chat/get-media")
    public ResponseEntity<GetMediaResponse> getMedia(@Valid @RequestBody GetMediaRequest request) {
        log.info("📥 Internal request to download media: sellerId={}", request.sellerId());
        if (request.messageJson() == null || request.messageJson().isBlank()) {
            log.warn("Missing messageJson in get-media request for sellerId={}", request.sellerId());
            return ResponseEntity.badRequest().build();
        }
        JsonNode messageNode;
        try {
            messageNode = objectMapper.readTree(request.messageJson());
        } catch (JsonProcessingException e) {
            log.warn("Invalid messageJson for sellerId={}: {}", request.sellerId(), LogSanitizer.sanitize(e.getMessage()));
            return ResponseEntity.badRequest().build();
        }
        EvolutionApiService.GetMediaResponse evoResp = evolutionApiService.getBase64FromMediaMessage(
                request.sellerId(), messageNode);
        return ResponseEntity.ok(new GetMediaResponse(evoResp.base64(), evoResp.mimetype()));
    }

    @GetMapping("/api/internal/seller/{sellerId}/prompt")
    public PromptResponse getSellerPrompt(@PathVariable UUID sellerId) {
        return new PromptResponse(sellerService.getCustomPrompt(sellerId));
    }

    private static void validateLogMessageRequest(LogMessageRequest request) {
        if (request == null) {
            throw badRequest("request body is required.");
        }
        if (request.sellerId() == null) {
            throw badRequest("sellerId is required.");
        }
        if (!StringUtils.hasText(request.phone())) {
            throw badRequest("phone is required.");
        }
        if (!StringUtils.hasText(request.role())) {
            throw badRequest("role is required.");
        }
        if (!StringUtils.hasText(request.content())) {
            throw badRequest("content is required.");
        }
        if (!StringUtils.hasText(request.messageId())) {
            throw badRequest("messageId is required for idempotent logging.");
        }
    }

    private static ResponseStatusException badRequest(String reason) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
    }
}
