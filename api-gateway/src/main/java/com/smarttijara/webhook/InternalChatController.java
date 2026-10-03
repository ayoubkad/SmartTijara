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
import com.smarttijara.conversation.FailedAgentReplyService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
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

    public record SendReplyRequest(
            @NotNull UUID sellerId,
            @NotBlank @Size(max = 32) String phone,
            @NotBlank @Size(max = 8_000) String agentReply,
            @Size(max = 2_000) String mediaUrl,
            @Size(max = 64) String mediaType,
            @Size(max = 256) String sourceMessageId,
            @Size(max = 256) String clientMessageId
    ) {
        public SendReplyRequest(UUID sellerId, String phone, String agentReply, String mediaUrl, String mediaType) {
            this(sellerId, phone, agentReply, mediaUrl, mediaType, null, null);
        }

        public SendReplyRequest(UUID sellerId, String phone, String agentReply, String mediaUrl, String mediaType, String sourceMessageId) {
            this(sellerId, phone, agentReply, mediaUrl, mediaType, sourceMessageId, null);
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
    public ResponseEntity<Void> sendReply(@Valid @RequestBody SendReplyRequest request) {
        conversationService.requireWhatsAppAvailable(request.sellerId());
        String customerReply = CustomerMessageSanitizer.forCustomer(request.agentReply());
        log.info("📩 Internal request to send reply: sellerId={}, phone={}",
                request.sellerId(), LogSanitizer.maskPhone(request.phone()));

        String sourceMsgId = request.resolvedSourceMessageId();
        if (StringUtils.hasText(sourceMsgId)) {
            String dedupReplyKey = "smarttijara:dedup:reply:" + request.sellerId() + ":" + sourceMsgId;
            try {
                Boolean isNewReply = redisTemplate.opsForValue().setIfAbsent(dedupReplyKey, "1", Duration.ofSeconds(60));
                if (Boolean.FALSE.equals(isNewReply)) {
                    log.info("⏩ [Reply Deduplication] Skipping duplicate outgoing reply dispatch sellerId={}, phone={}, sourceMessageId={}",
                            request.sellerId(), LogSanitizer.maskPhone(request.phone()), sourceMsgId);
                    return ResponseEntity.ok().build();
                }
            } catch (Exception e) {
                log.warn("⚠️ [Reply Deduplication Fail-Open] Redis error during reply deduplication check for sellerId={}, sourceMessageId={}: {}. Proceeding with dispatch.",
                        request.sellerId(), sourceMsgId, e.getMessage());
            }
        }
        
        try {
            CompletableFuture.runAsync(() -> {
            // Phase 1: Local DB Persistence (Deterministic)
            try {
                conversationService.requireWhatsAppAvailable(request.sellerId());
                conversationService.recordAiReply(request.sellerId(), request.phone(), customerReply);
            } catch (Exception dbEx) {
                log.error("🚨 [Critical DB Failure] AI reply could not be recorded in history for phone={}. Aborting to prevent split-state: {}", 
                        LogSanitizer.maskPhone(request.phone()), dbEx.getClass().getSimpleName());
                // The database is likely unavailable or a severe integrity issue occurred.
                // We abort early so we don't dispatch an orphaned message to WhatsApp.
                return;
            }

            // Phase 2: External Network Dispatch (Strictly for DLQ routing)
            try {
                String remoteJid = request.phone().contains("@") ? request.phone() : request.phone() + "@s.whatsapp.net";
                if (StringUtils.hasText(request.mediaUrl())) {
                    evolutionApiService.sendMediaMessage(
                            request.sellerId(),
                            remoteJid,
                            request.mediaUrl().trim(),
                            request.mediaType(),
                            customerReply
                    );
                } else {
                    evolutionApiService.sendTextMessage(request.sellerId(), remoteJid, customerReply);
                }
            } catch (Exception netEx) {
                log.warn("⚠️ [Network Delivery Failure] WhatsApp dispatch failed, routing to DB Dead-Letter Queue for phone={}", 
                        LogSanitizer.maskPhone(request.phone()));
                
                // Truncation protection for DB bounds
                String safeErrorMessage = netEx.getMessage() != null ? netEx.getMessage() : "Unknown Network Error";
                if (safeErrorMessage.length() > 500) {
                    safeErrorMessage = safeErrorMessage.substring(0, 500);
                }

                try {
                    failedAgentReplyService.saveFailedReply(
                            request.sellerId(), 
                            request.phone(), 
                            customerReply,
                            safeErrorMessage
                    );
                } catch (Exception dlqEx) {
                    log.error("🛑 [DLQ Failure] Could not write to Dead-Letter Queue: {}", dlqEx.getMessage(), dlqEx);
                }
            }
            }, aiCallExecutor);
        } catch (RejectedExecutionException rejected) {
            log.warn("AI executor saturated; declining internal reply dispatch sellerId={}", request.sellerId());
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        }
        
        return ResponseEntity.ok().build();
    }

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
