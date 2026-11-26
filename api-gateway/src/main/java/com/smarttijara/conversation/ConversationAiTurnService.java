package com.smarttijara.conversation;

import com.smarttijara.conversation.AiTurnModels.OrderReceiptCommand;
import com.smarttijara.conversation.AiTurnModels.ProductImageReplyCommand;
import com.smarttijara.conversation.AiTurnModels.ReplyDeliveryCommand;
import com.smarttijara.conversation.AiTurnModels.RuntimeAdapters;
import com.smarttijara.instagram.InstagramMediaUrlPolicy;
import com.smarttijara.instagram.InstagramMessageAttachment;
import com.smarttijara.instagram.InstagramProductImageDelivery;
import com.smarttijara.instagram.InstagramProperties;
import com.smarttijara.order.CheckoutContextService;
import com.smarttijara.product.OutboundProductMedia;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;

/** Durable source/batch claim and delivery boundary shared by the existing AI worker and provider sender. */
@Service
public class ConversationAiTurnService {
    private final RuntimeAdapters adapters;
    private final AiTurnPersistenceSupport store;
    private final AiTurnClaimService claimService;
    private final AiReplyDeliveryService deliveryService;

    public ConversationAiTurnService(JdbcTemplate jdbc, ConversationRepository repository,
            @Lazy ConversationService conversations, InstagramMessagingGateway sender,
            StringRedisTemplate redis, Clock clock, InstagramProperties properties,
            PlatformTransactionManager transactionManager) {
        this.adapters = new RuntimeAdapters(properties);
        this.store = new AiTurnPersistenceSupport(jdbc, repository, conversations, clock, transactionManager);
        this.claimService = new AiTurnClaimService(store, new AiTurnIntakeHistoryMapper(store, adapters), redis, adapters);
        this.deliveryService = new AiReplyDeliveryService(store, sender, adapters);
    }

    @Value("${smarttijara.conversation.auto-release-minutes:5}")
    public void setAutoReleaseMinutes(int autoReleaseMinutes) { adapters.autoReleaseMinutes = autoReleaseMinutes; }

    @Autowired(required = false)
    public void setMedia(ConversationMediaRepository media, InstagramProductImageDelivery productImages) {
        adapters.media = media; adapters.productImages = productImages;
    }

    @Autowired(required = false)
    public void setOutboundMediaPolicy(InstagramMediaUrlPolicy outboundMedia) {
        adapters.outboundMedia = outboundMedia;
    }

    @Autowired(required = false)
    public void setCheckoutContext(CheckoutContextService checkoutContext) { adapters.checkoutContext = checkoutContext; }

    @Autowired(required = false)
    public void setReplyMetrics(AiReplyMetrics replyMetrics) { adapters.replyMetrics = replyMetrics; }

    /** Called only for a newly inserted customer message, inside the inbound persistence transaction. */
    public void queue(UUID sellerId, UUID conversationId, String sourceMessageId) {
        claimService.queue(sellerId, conversationId, sourceMessageId);
    }

    @Async("webhookExecutor")
    @Scheduled(fixedDelayString = "${smarttijara.instagram.ai-dispatch-delay-ms:1000}")
    public void dispatchQueued() { claimService.dispatchQueued(); }

    public ClaimResponse claim(ClaimRequest request) { return claimService.claim(request); }

    /** Readmission precedes the common Redis buffer: a terminal/stale replay cannot extend its quiet window. */
    public AdmissionResponse admit(AdmissionRequest request) { return claimService.admit(request); }

    /** One shared request UUID binds every fresh source consumed by a single generation/reply. */
    public BatchClaimResponse claimBatch(BatchClaimRequest request) { return claimService.claimBatch(request); }

    public void fail(FailRequest request) { deliveryService.fail(request); }

    /** Consume a non-semantic legacy batch without inference, outbound side effects or business escalation. */
    public void complete(CompleteRequest request) { deliveryService.complete(request); }

    public void sendReply(UUID sellerId, UUID conversationId, String sourceMessageId, UUID requestId, String text) {
        sendReply(sellerId, conversationId, sourceMessageId, requestId, text, AiReplyMetadata.LEGACY);
    }

    public String sendReply(UUID sellerId, UUID conversationId, String sourceMessageId, UUID requestId, String text,
            AiReplyMetadata metadata) {
        return deliveryService.sendReply(new ReplyDeliveryCommand(
                sellerId, conversationId, sourceMessageId, requestId, text, metadata, null, false, List.of()));
    }

    public String sendProductImage(UUID sellerId, UUID conversationId, String sourceMessageId, UUID requestId,
            UUID productId, String imageUrl, AiReplyMetadata metadata) {
        return deliveryService.sendProductImage(new ProductImageReplyCommand(sellerId, conversationId, sourceMessageId, requestId, productId, imageUrl, metadata));
    }

    public String sendProductGallery(ProductGalleryReplyRequest request) {
        return deliveryService.sendReply(new ReplyDeliveryCommand(
                request.sellerId(), request.conversationId(), request.sourceMessageId(), request.requestId(),
                request.text(), request.metadata(), null, false,
                request.gallery() == null ? List.of() : request.gallery()));
    }

    /** Prove non-attempt only while excluding every competing reservation for this owned source. */
    public String rejectProductImage(UUID sellerId, UUID conversationId, String sourceMessageId, UUID requestId) {
        return deliveryService.rejectProductImage(sellerId, conversationId, sourceMessageId, requestId);
    }

    public String sendOrderReceipt(UUID sellerId, UUID conversationId, String sourceMessageId, UUID requestId,
            UUID orderId, String languageHint, AiReplyMetadata metadata) {
        return deliveryService.sendOrderReceipt(new OrderReceiptCommand(sellerId, conversationId, sourceMessageId, requestId, orderId, languageHint, metadata));
    }

    public String deliveredContent(UUID sellerId, UUID conversationId, String sourceMessageId, UUID requestId) {
        return deliveryService.deliveredContent(sellerId, conversationId, sourceMessageId, requestId);
    }

    /** Called inside the same conversation row lock as takeover/resolve; release never revives these sources. */
    public void cancelPending(UUID sellerId, UUID conversationId) {
        store.cancelPending(sellerId, conversationId, adapters.checkoutContext != null);
    }

    /** Terminal recovery only: a lost claim/send response never restarts inference or resends a reply. */
    public void expireStaleTurns() { store.expireStaleTurns(); }

    public record ProductGalleryReplyRequest(
            UUID sellerId,
            UUID conversationId,
            String sourceMessageId,
            UUID requestId,
            String text,
            AiReplyMetadata metadata,
            List<OutboundProductMedia> gallery) {}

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
                List<HistoryMessage> history, SourceMessage message) {
            this(result, reason, requestId, conversation, history, message, null, List.of());
        }
    }

    public record BatchClaimResponse(String result, String reason, UUID requestId,
            ConversationDTOs.ConversationSummary conversation, List<HistoryMessage> history,
            List<SourceMessage> messages, String sourceMessageId, CheckoutContextService.ContextResponse checkoutContext,
            List<HistoryMessage> checkoutIntakeHistory) {
        public BatchClaimResponse(String result, String reason, UUID requestId, ConversationDTOs.ConversationSummary conversation,
                List<HistoryMessage> history, List<SourceMessage> messages, String sourceMessageId) {
            this(result, reason, requestId, conversation, history, messages, sourceMessageId, null, List.of());
        }
    }

    public record HistoryMessage(String role, String content, Instant createdAt) {
        public HistoryMessage(String role, String content) { this(role, content, null); }
    }

    public record SourceMessage(String id, String content, Instant createdAt, String sourceKind, String sourceSubtype,
            Integer attachmentCount, List<InstagramMessageAttachment> attachments, Long mediaRevision) {
        public SourceMessage(String id, String content, Instant createdAt) {
            this(id, content, createdAt, null, null, null, null, null);
        }
    }
}
