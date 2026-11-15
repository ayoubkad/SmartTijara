package com.smarttijara.order;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.conversation.ConversationRepository;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class WhatsAppPurchaseService {
    private final JdbcTemplate jdbc;
    private final ConversationRepository conversations;
    private final OrderItemPreparationService pricing;
    private final OrderRepository orders;
    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;
    private final Clock clock;

    public record ContextRequest(@NotNull UUID sellerId, @NotNull UUID conversationId,
            @NotBlank @Size(max = 512) String sourceMessageId, @NotNull Long aiEpoch) {}
    public record QuoteRequest(@NotNull UUID sellerId, @NotNull UUID conversationId,
            @NotBlank @Size(max = 512) String sourceMessageId, @NotNull Long aiEpoch,
            UUID purchaseId, @Valid @Size(min = 1, max = 20) List<OrderDTOs.OrderItemRequest> items,
            @Size(max = 150) String deliveryName, @Size(max = 30) String deliveryPhone,
            @Size(max = 100) String shippingCity, @Size(max = 1000) String shippingAddress) {
        ContextRequest context() { return new ContextRequest(sellerId, conversationId, sourceMessageId, aiEpoch); }
    }
    public record ReviewRequest(@NotNull UUID sellerId, @NotNull UUID conversationId,
            @NotBlank @Size(max = 512) String sourceMessageId, @NotNull Long aiEpoch,
            @NotNull UUID purchaseId, @NotBlank String fingerprint, @NotBlank String decision,
            @Size(max = 512) String reviewSourceMessageId) {
        ContextRequest context() { return new ContextRequest(sellerId, conversationId, sourceMessageId, aiEpoch); }
    }
    public record Source(long sequence, String messageId, String text, Instant occurredAt,
            Instant receivedAt, boolean eligible) {}
    public record QuoteItem(UUID productId, String productName, int quantity, String catalogUnitPrice,
            String unitPrice, String lineDiscount, String lineTotal) {}
    public record Delivery(String deliveryName, String deliveryPhone, String shippingCity, String shippingAddress) {}
    public record Purchase(UUID purchaseId, String fingerprint, List<QuoteItem> items,
            String subtotal, String discount, String total, String summary, Instant createdAt,
            Instant presentedAt, String status, String approvalSourceMessageId, long reviewedSequence,
            Delivery delivery, UUID orderId) {}
    public record State(String channel, String participantHash, long epoch, long sequence, Instant latestOccurredAt,
            List<Source> sources, Purchase purchase) {}
    public record Response(String status, UUID purchaseId, String fingerprint, String currency,
            List<QuoteItem> items, String subtotal, String discount, String total, String additionalCharges,
            String summary, String approvalSourceMessageId, Source source, List<Source> sources,
            Delivery delivery, String reason, OrderDTOs.OrderResponse receipt) {}

    private WhatsAppQuoteEvaluator evaluator() {
        return new WhatsAppQuoteEvaluator(pricing, orders, mapper, clock);
    }

    private WhatsAppPurchaseStore store() {
        return new WhatsAppPurchaseStore(jdbc, conversations, orders, mapper, clock);
    }

    private WhatsAppPurchaseAuthorizer authorizer(WhatsAppPurchaseStore store) {
        return new WhatsAppPurchaseAuthorizer(store, redis, clock);
    }

    @Transactional
    public void recordCustomerSource(UUID sellerId, UUID conversationId, long epoch, String messageId,
            String text, Instant occurredAt) {
        recordCustomerSource(sellerId, conversationId, epoch, messageId, text, occurredAt, Instant.now(clock));
    }

    @Transactional
    public void recordCustomerSource(UUID sellerId, UUID conversationId, long epoch, String messageId,
            String text, Instant occurredAt, Instant receivedAt) {
        authorizer(store()).recordCustomerSource(new WhatsAppPurchaseAuthorizer.CustomerSourceCommand(
                sellerId, conversationId, epoch, messageId, text, occurredAt, receivedAt));
    }

    @Transactional
    public Response context(ContextRequest request) {
        return authorizer(store()).context(request);
    }

    @Transactional
    public Response quote(QuoteRequest request) {
        WhatsAppPurchaseStore purchaseStore = store();
        WhatsAppPurchaseAuthorizer auth = authorizer(purchaseStore);
        WhatsAppQuoteEvaluator eval = evaluator();
        State state = auth.proof(request.context());
        Source source = WhatsAppPurchaseStore.latest(state);
        if (!source.eligible()) throw WhatsAppPurchaseStore.rejected("PURCHASE_STALE_SOURCE");
        Response consumed = eval.checkAlreadyConsumed(request, state, source);
        if (consumed != null) return consumed;
        WhatsAppQuoteEvaluator.EvaluatedQuote evaluated = eval.evaluateQuote(request, state, source);
        State next = WhatsAppPurchaseStore.withPurchase(state, evaluated.purchase());
        purchaseStore.write(request.sellerId(), request.conversationId(), next);
        String reason = evaluated.approved() ? null : "PURCHASE_CONFIRMATION_REQUIRED";
        return purchaseStore.buildResponse(new WhatsAppPurchaseAuthorizer.PurchaseResponseContext(
                next, source, reason, request.sellerId(), request.conversationId()));
    }

    @Transactional
    public Response review(ReviewRequest request) {
        return authorizer(store()).review(request);
    }

    @Transactional
    public void summarySent(UUID sellerId, UUID conversationId, String text) {
        authorizer(store()).summarySent(sellerId, conversationId, text);
    }

    public boolean replyCurrent(UUID sellerId, UUID conversationId, String sourceMessageId) {
        return authorizer(store()).replyCurrent(sellerId, conversationId, sourceMessageId);
    }

    public OrderDTOs.CreateOrderRequest authorize(OrderDTOs.CreateOrderRequest request) {
        return authorizer(store()).authorize(request, pricing, evaluator());
    }

    public void verifyPrepared(OrderDTOs.CreateOrderRequest request, OrderItemPreparationService.PreparedOrder prepared) {
        authorizer(store()).verifyPrepared(request, prepared, evaluator());
    }

    public void consume(OrderDTOs.CreateOrderRequest request, OrderDTOs.OrderResponse receipt) {
        authorizer(store()).consume(request, receipt);
    }
}
