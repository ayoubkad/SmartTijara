package com.smarttijara.webhook;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.auth.PromptResponse;
import com.smarttijara.auth.SellerService;
import com.smarttijara.conversation.ConversationAiTurnService;
import com.smarttijara.conversation.ConversationHistoryService;
import com.smarttijara.conversation.ConversationService;
import com.smarttijara.conversation.FailedAgentReplyService;
import com.smarttijara.product.ProductMediaCatalog;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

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

    private final ProductMediaCatalog productMediaCatalog;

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
            UUID orderId,
            @Size(max = 16) String mediaMode,
            @Size(max = 3) List<UUID> browseProductIds
    ) {
        public SendReplyRequest(UUID sellerId, String phone, String agentReply, String mediaUrl,
                String mediaType, String sourceMessageId, String clientMessageId, String channel,
                UUID conversationId, UUID requestId, Boolean escalationNotice, Long aiEpoch,
                String generationOutcome, String failureCategory, UUID productId, UUID orderId) {
            this(sellerId, phone, agentReply, mediaUrl, mediaType, sourceMessageId, clientMessageId,
                    channel, conversationId, requestId, escalationNotice, aiEpoch, generationOutcome, failureCategory,
                    productId, orderId, null, null);
        }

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

        public SendReplyRequest(UUID sellerId, String phone, String agentReply, String mediaUrl,
                String mediaType, String sourceMessageId) {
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
            if (StringUtils.hasText(sourceMessageId)) return sourceMessageId.trim();
            if (StringUtils.hasText(clientMessageId)) return clientMessageId.trim();
            return null;
        }

        public String normalizedMediaMode() {
            if (!StringUtils.hasText(mediaMode)) return null;
            return mediaMode.trim().toUpperCase(Locale.ROOT);
        }
    }

    public record GetMediaRequest(@NotNull UUID sellerId, @NotBlank @Size(max = 1_000_000) String messageJson) {}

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

    public record ImageNonAttempt(String outcome, String channel, UUID sellerId, UUID conversationId,
            String sourceMessageId, UUID requestId, String intent, UUID productId, String mediaUrl,
            String mediaType, String reason) {}

    @PostMapping("/api/internal/chat/send-reply")
    public ResponseEntity<?> sendReply(@Valid @RequestBody SendReplyRequest request) {
        return new InternalChatDispatchService(new InternalChatDispatchService.DispatchDependencies(
                conversationService, failedAgentReplyService, redisTemplate,
                aiCallExecutor, providerAiTurns, productMediaCatalog))
                .sendReply(request);
    }

    @PostMapping("/api/internal/chat/log-message")
    public ResponseEntity<Void> logMessage(@Valid @RequestBody LogMessageRequest request) {
        InternalChatDispatchService.logMessage(request, conversationHistoryService, liveChatDebouncer);
        return ResponseEntity.ok().build();
    }

    @PostMapping("/api/internal/chat/get-media")
    public ResponseEntity<GetMediaResponse> getMedia(@Valid @RequestBody GetMediaRequest request) {
        return InternalChatDispatchService.getMedia(request, objectMapper, evolutionApiService);
    }

    @GetMapping("/api/internal/seller/{sellerId}/prompt")
    public PromptResponse getSellerPrompt(@PathVariable UUID sellerId) {
        return sellerService.getInternalPromptConfig(sellerId);
    }
}
