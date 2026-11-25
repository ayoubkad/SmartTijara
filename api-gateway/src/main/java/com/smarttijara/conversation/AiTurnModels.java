package com.smarttijara.conversation;

import com.smarttijara.instagram.InstagramMediaUrlPolicy;
import com.smarttijara.instagram.InstagramProductImageDelivery;
import com.smarttijara.instagram.InstagramProperties;
import com.smarttijara.instagram.InstagramSourceMetadata;
import com.smarttijara.order.CheckoutContextService;
import com.smarttijara.product.OutboundProductMedia;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.server.ResponseStatusException;

/** Internal commands, value records, runtime adapter holder, and stage logging for Instagram AI turns. */
final class AiTurnModels {
    private static final Logger AUDIT_LOG = LoggerFactory.getLogger(ConversationAiTurnService.class);
    private static final Pattern ARABIC_CHARS = Pattern.compile("(?s).*[\\p{IsArabic}].*");

    private AiTurnModels() {}

    static final class RuntimeAdapters {
        final InstagramProperties properties;
        final AtomicBoolean dispatching = new AtomicBoolean();
        AiReplyMetrics replyMetrics;
        CheckoutContextService checkoutContext;
        ConversationMediaRepository media;
        InstagramProductImageDelivery productImages;
        InstagramMediaUrlPolicy outboundMedia;
        int autoReleaseMinutes = 5;

        RuntimeAdapters(InstagramProperties properties) {
            this.properties = properties;
        }
    }

    record Source(
            long id,
            String content,
            Instant occurredAt,
            String status,
            UUID requestId,
            Instant updatedAt,
            InstagramSourceMetadata metadata) {}

    record BoundSource(String messageId, Source source) {}

    record Prepared(String messageId, Instant occurredAt, AiReplyMetadata metadata) {}

    record ReceiptSnapshot(long orderNumber, BigDecimal amount, String currency) {}

    record ReplyDeliveryCommand(
            UUID sellerId,
            UUID conversationId,
            String sourceMessageId,
            UUID requestId,
            String text,
            AiReplyMetadata metadata,
            InstagramProductImageDelivery.ProductImage productImage,
            boolean verifiedReceipt,
            List<OutboundProductMedia> gallery) {

        ReplyDeliveryCommand withReplyMetadata(AiReplyMetadata normalizedMetadata) {
            return new ReplyDeliveryCommand(
                    sellerId, conversationId, sourceMessageId, requestId,
                    text, normalizedMetadata, productImage, verifiedReceipt, gallery);
        }

        ReplyDeliveryCommand withProductImage(InstagramProductImageDelivery.ProductImage resolvedImage) {
            return new ReplyDeliveryCommand(
                    sellerId, conversationId, sourceMessageId, requestId,
                    resolvedImage.content(), metadata, resolvedImage, false, gallery);
        }
    }

    record ProductImageReplyCommand(
            UUID sellerId,
            UUID conversationId,
            String sourceMessageId,
            UUID requestId,
            UUID productId,
            String imageUrl,
            AiReplyMetadata metadata) {
        ReplyDeliveryCommand toDeliveryCommand(InstagramProductImageDelivery.ProductImage image) {
            return new ReplyDeliveryCommand(
                    sellerId, conversationId, sourceMessageId, requestId,
                    image.content(), metadata, image, false, List.of());
        }
    }

    record OrderReceiptCommand(
            UUID sellerId,
            UUID conversationId,
            String sourceMessageId,
            UUID requestId,
            UUID orderId,
            String languageHint,
            AiReplyMetadata metadata) {}

    record ReplyUpdateCommand(
            Conversation conversation,
            String messageId,
            String text,
            String delivery,
            Instant occurredAt,
            String requestId,
            AiReplyMetadata metadata) {}

    record SendFailureCommand(
            Conversation conversation,
            Source source,
            Prepared prepared,
            String reply,
            UUID requestId,
            String reason,
            boolean escalation) {}

    static Logger auditLog() {
        return AUDIT_LOG;
    }

    static void stage(String capability, UUID requestId, String result, String reason) {
        AUDIT_LOG.info("event={} channel=INSTAGRAM request_id={} result={} reason={} timestamp={}",
                capability, requestId, result, reason, Instant.now());
    }

    static AiReplyMetadata replyMetadata(Map<String, Object> row) {
        return AiReplyMetadata.from((String) row.get("generation_outcome"), (String) row.get("failure_category"));
    }

    static boolean isConversationEligible(Conversation conversation) {
        return conversation.isInstagram() && MessageClassifier.isAiManagedStatus(conversation.getStatus());
    }

    static boolean isValidClassification(String classification) {
        return MessageClassifier.AI_HANDLING.equals(classification)
                || MessageClassifier.HOT_LEAD.equals(classification)
                || MessageClassifier.REQUIRES_ATTENTION.equals(classification);
    }

    static String safeSendReason(RuntimeException failure) {
        if (!(failure instanceof ResponseStatusException response)) {
            return "PROVIDER_OR_TRANSPORT_FAILURE";
        }
        String reason = response.getReason();
        if ("INSTAGRAM_REPLY_WINDOW_CLOSED".equals(reason)) {
            return "REPLY_WINDOW_CLOSED";
        }
        if ("INSTAGRAM_RECONNECT_REQUIRED".equals(reason)) {
            return "TOKEN_UNAVAILABLE";
        }
        return mapStatusReason(response.getStatusCode());
    }

    private static String mapStatusReason(HttpStatusCode statusCode) {
        return switch (statusCode.value()) {
            case 409 -> "TOKEN_OR_WINDOW_UNAVAILABLE";
            case 429 -> "RATE_LIMITED";
            case 400 -> "INVALID_OUTBOUND_TEXT";
            case 404 -> "INTEGRATION_UNAVAILABLE";
            default -> "PROVIDER_OR_TRANSPORT_FAILURE";
        };
    }

    static String formatOrderReceipt(ReceiptSnapshot receipt, OrderReceiptCommand cmd) {
        validateReceiptAmountAndCurrency(receipt);
        String number = "#CMD-" + String.format(Locale.ROOT, "%06d", receipt.orderNumber());
        String total = receipt.amount().setScale(2, RoundingMode.UNNECESSARY).toPlainString() + " MAD";
        String languageHint = cmd.languageHint();
        if (languageHint != null && ARABIC_CHARS.matcher(languageHint).matches()) {
            return "تم تسجيل وتأكيد طلبك " + ".\nالمجموع: " + total;
        }
        if (languageHint != null && languageHint.toLowerCase(Locale.ROOT).contains("your order")) {
            return "Your order " + number + " has been recorded and confirmed.\nTotal: " + total;
        }
        return "Votre commande " + number + " a été enregistrée et confirmée.\nTotal : " + total;
    }

    private static void validateReceiptAmountAndCurrency(ReceiptSnapshot receipt) {
        if (receipt.amount() == null || receipt.amount().signum() < 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "INVALID_ORDER_RECEIPT");
        }
        if (!"MAD".equals(receipt.currency())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "INVALID_ORDER_RECEIPT");
        }
    }
}
