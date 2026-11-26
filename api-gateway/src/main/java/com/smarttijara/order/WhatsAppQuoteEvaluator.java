package com.smarttijara.order;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.auth.PhoneNumberUtils;
import com.smarttijara.common.CustomerMessageSanitizer;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.util.StringUtils;

@Slf4j(topic = "com.smarttijara.order.WhatsAppPurchaseService")
final class WhatsAppQuoteEvaluator {
    static final Duration LIFETIME = Duration.ofMinutes(30);

    private final OrderItemPreparationService pricing;
    private final OrderRepository orders;
    private final ObjectMapper mapper;
    private final Clock clock;

    WhatsAppQuoteEvaluator(OrderItemPreparationService pricing, OrderRepository orders,
                           ObjectMapper mapper, Clock clock) {
        this.pricing = pricing;
        this.orders = orders;
        this.mapper = mapper;
        this.clock = clock;
    }

    record QuoteEvaluationInputs(
            WhatsAppPurchaseService.State state,
            WhatsAppPurchaseService.Source source,
            OrderItemPreparationService.PreparedOrder prepared,
            WhatsAppPurchaseService.Delivery delivery
    ) {}

    record EvaluatedQuote(WhatsAppPurchaseService.Purchase purchase, boolean approved) {}

    private record QuoteOutcome(
            UUID purchaseId,
            String fingerprint,
            boolean active,
            boolean unchanged,
            boolean approved
    ) {}

    private record QuoteAuditFlags(
            boolean fingerprintEqual,
            boolean deliveryReplaced,
            boolean deliveryAdded,
            boolean approved
    ) {}

    WhatsAppPurchaseService.Response checkAlreadyConsumed(
            WhatsAppPurchaseService.QuoteRequest request,
            WhatsAppPurchaseService.State state,
            WhatsAppPurchaseService.Source source) {
        WhatsAppPurchaseService.Purchase prior = state.purchase();
        if (request.purchaseId() != null && hasPersistedPurchaseOrder(request.sellerId(), request.purchaseId())) {
            if (matchesConsumedPrior(prior, request.purchaseId())) {
                return WhatsAppPurchaseStore.buildResponse(orders,
                        new WhatsAppPurchaseAuthorizer.PurchaseResponseContext(
                                state, source, "PURCHASE_CONSUMED", request.sellerId(), request.conversationId()));
            }
            throw WhatsAppPurchaseStore.rejected("PURCHASE_CONSUMED");
        }
        if (matchesConsumedPrior(prior, request.purchaseId())) {
            return WhatsAppPurchaseStore.buildResponse(orders,
                    new WhatsAppPurchaseAuthorizer.PurchaseResponseContext(
                            state, source, "PURCHASE_CONSUMED", request.sellerId(), request.conversationId()));
        }
        return null;
    }

    private boolean hasPersistedPurchaseOrder(UUID sellerId, UUID purchaseId) {
        return orders.findBySellerIdAndIdempotencyKey(sellerId, "wapp:" + purchaseId).isPresent();
    }

    private static boolean matchesConsumedPrior(WhatsAppPurchaseService.Purchase prior, UUID purchaseId) {
        if (prior == null || !"CONSUMED".equals(prior.status())) return false;
        return prior.purchaseId().equals(purchaseId);
    }

    EvaluatedQuote evaluateQuote(WhatsAppPurchaseService.QuoteRequest request,
                                 WhatsAppPurchaseService.State state,
                                 WhatsAppPurchaseService.Source source) {
        validateBasketSize(request.items());
        var prepared = pricing.prepare(request.sellerId(), request.items(),
                OrderItemPreparationService.CatalogRequirement.REQUIRE_PRODUCT_ID);
        pricing.requireAvailable(prepared);
        var delivery = new WhatsAppPurchaseService.Delivery(
                trim(request.deliveryName()), trim(request.deliveryPhone()),
                trim(request.shippingCity()), trim(request.shippingAddress()));
        var inputs = new QuoteEvaluationInputs(state, source, prepared, delivery);
        return buildEvaluatedQuote(request, inputs);
    }

    private static void validateBasketSize(List<OrderDTOs.OrderItemRequest> items) {
        if (items == null || items.isEmpty()) {
            throw WhatsAppPurchaseStore.rejected("PURCHASE_INVALID_BASKET");
        }
        if (items.size() > 20) {
            throw WhatsAppPurchaseStore.rejected("PURCHASE_INVALID_BASKET");
        }
    }

    private EvaluatedQuote buildEvaluatedQuote(WhatsAppPurchaseService.QuoteRequest request, QuoteEvaluationInputs inputs) {
        WhatsAppPurchaseService.Purchase prior = inputs.state().purchase();
        boolean active = isActiveUnexpiredPurchase(prior);
        validateQuoteTransition(active, prior, inputs.state(), request.purchaseId());
        String fingerprint = fingerprint(inputs.prepared());
        boolean fingerprintMatches = active && prior.fingerprint().equals(fingerprint);
        boolean deliveryReplaced = active && changedExistingDelivery(prior.delivery(), inputs.delivery());
        boolean deliveryAdded = active && addedDelivery(prior.delivery(), inputs.delivery());
        boolean unchanged = fingerprintMatches && !deliveryReplaced;
        boolean approved = unchanged && "APPROVED".equals(prior.status());
        logQuoteEvaluation(prior, inputs.source(), new QuoteAuditFlags(
                fingerprintMatches, deliveryReplaced, deliveryAdded, approved));
        var outcome = new QuoteOutcome(resolvePurchaseId(active, prior), fingerprint, active, unchanged, approved);
        return new EvaluatedQuote(assemblePurchase(outcome, prior, inputs), approved);
    }

    private boolean isActiveUnexpiredPurchase(WhatsAppPurchaseService.Purchase prior) {
        if (prior == null) return false;
        if ("CONSUMED".equals(prior.status()) || "CANCELLED".equals(prior.status())) return false;
        return prior.createdAt().isAfter(Instant.now(clock).minus(LIFETIME));
    }

    private static void validateQuoteTransition(boolean active, WhatsAppPurchaseService.Purchase prior,
                                                WhatsAppPurchaseService.State state, UUID requestedPurchaseId) {
        if (!active) {
            if (requestedPurchaseId != null) {
                throw WhatsAppPurchaseStore.rejected("PURCHASE_NEW_ID_SERVER_GENERATED");
            }
            return;
        }
        if (!WhatsAppPurchaseStore.pending(state).isEmpty()) {
            throw WhatsAppPurchaseStore.rejected("PURCHASE_SOURCE_GAP");
        }
        assertMatchingActivePurchaseId(prior.purchaseId(), requestedPurchaseId);
    }

    private static void assertMatchingActivePurchaseId(UUID activePurchaseId, UUID requestedPurchaseId) {
        if (requestedPurchaseId != null && !requestedPurchaseId.equals(activePurchaseId)) {
            throw WhatsAppPurchaseStore.rejected("PURCHASE_STATE_CHANGED");
        }
    }

    private static UUID resolvePurchaseId(boolean active, WhatsAppPurchaseService.Purchase prior) {
        if (active) return prior.purchaseId();
        UUID purchaseId = UUID.randomUUID();
        if (prior != null && prior.purchaseId().equals(purchaseId)) {
            throw WhatsAppPurchaseStore.rejected("PURCHASE_NEW_ID_REQUIRED");
        }
        return purchaseId;
    }

    private WhatsAppPurchaseService.Purchase assemblePurchase(
            QuoteOutcome outcome,
            WhatsAppPurchaseService.Purchase prior,
            QuoteEvaluationInputs inputs) {
        List<WhatsAppPurchaseService.QuoteItem> items = quoteItems(inputs.prepared());
        String summaryText = resolveSummaryText(outcome.unchanged(), prior, items, inputs.prepared());
        Instant createdAt = outcome.active() ? prior.createdAt() : Instant.now(clock);
        Instant presentedAt = outcome.unchanged() ? prior.presentedAt() : null;
        String status = outcome.approved() ? "APPROVED" : "QUOTED";
        String approvalMsgId = outcome.approved() ? prior.approvalSourceMessageId() : null;
        long reviewedSeq = outcome.unchanged() ? prior.reviewedSequence() : inputs.state().sequence();
        var mergedDelivery = mergeDelivery(outcome.active() ? prior.delivery() : null, inputs.delivery());
        return new WhatsAppPurchaseService.Purchase(
                outcome.purchaseId(), outcome.fingerprint(), items, money(inputs.prepared().subtotal()),
                money(inputs.prepared().discount()), money(inputs.prepared().total()),
                summaryText, createdAt, presentedAt, status, approvalMsgId, reviewedSeq, mergedDelivery, null);
    }

    private static String resolveSummaryText(
            boolean unchanged,
            WhatsAppPurchaseService.Purchase prior,
            List<WhatsAppPurchaseService.QuoteItem> items,
            OrderItemPreparationService.PreparedOrder prepared) {
        if (unchanged && prior.presentedAt() != null) {
            return prior.summary();
        }
        return summary(items, prepared.discount(), prepared.total());
    }

    private static void logQuoteEvaluation(WhatsAppPurchaseService.Purchase prior,
                                           WhatsAppPurchaseService.Source source,
                                           QuoteAuditFlags flags) {
        log.info("event=WA_PURCHASE_QUOTE state_before={} state_after={} source_sequence={} fingerprint_equal={} delivery_replaced={} delivery_added={}",
                prior == null ? "NONE" : prior.status(),
                flags.approved() ? "APPROVED" : "QUOTED",
                source.sequence(), flags.fingerprintEqual(), flags.deliveryReplaced(), flags.deliveryAdded());
    }

    String fingerprint(OrderItemPreparationService.PreparedOrder prepared) {
        try {
            List<Map<String, Object>> items = prepared.items().stream()
                    .sorted(Comparator.comparing((OrderItemPreparationService.PreparedItem item) -> item.productId().toString())
                            .thenComparing(item -> money(item.agreedUnitPrice()))
                            .thenComparingInt(OrderItemPreparationService.PreparedItem::quantity))
                    .map(WhatsAppQuoteEvaluator::toFingerprintLine).toList();
            Map<String, Object> commercial = new TreeMap<>();
            commercial.put("currency", "MAD");
            commercial.put("items", items);
            commercial.put("additionalCharges", "0.00");
            commercial.put("discount", money(prepared.discount()));
            commercial.put("total", money(prepared.total()));
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(mapper.writeValueAsBytes(commercial)));
        } catch (Exception failure) {
            throw WhatsAppPurchaseStore.rejected("PURCHASE_INVALID_BASKET");
        }
    }

    private static Map<String, Object> toFingerprintLine(OrderItemPreparationService.PreparedItem item) {
        Map<String, Object> line = new TreeMap<>();
        line.put("productId", item.productId().toString());
        line.put("quantity", item.quantity());
        line.put("catalogUnitPrice", money(item.catalogPrice()));
        line.put("unitPrice", money(item.agreedUnitPrice()));
        return line;
    }

    static OrderDTOs.CreateOrderRequest canonical(OrderDTOs.CreateOrderRequest request,
                                                  WhatsAppPurchaseService.Purchase purchase) {
        List<OrderDTOs.OrderItemRequest> items = purchase.items().stream()
                .map(item -> new OrderDTOs.OrderItemRequest(
                        item.productId(), item.productName(), item.quantity(), new BigDecimal(item.unitPrice())))
                .toList();
        return new OrderDTOs.CreateOrderRequest(
                request.sellerId(), request.conversationId(), "wapp:" + purchase.purchaseId(),
                request.deliveryName(), request.deliveryPhone(), null, request.shippingCity(), request.shippingAddress(),
                null, null, null, null, items, "AI", null, request.sourceMessageId(), request.requestId(),
                request.aiEpoch(), purchase.purchaseId(), purchase.fingerprint());
    }

    static String trim(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    static boolean changedExistingDelivery(WhatsAppPurchaseService.Delivery previous,
                                           WhatsAppPurchaseService.Delivery proposed) {
        if (previous == null) return false;
        if (changed(previous.deliveryName(), proposed.deliveryName())) return true;
        if (changed(comparablePhone(previous.deliveryPhone()), comparablePhone(proposed.deliveryPhone()))) return true;
        return changed(previous.shippingCity(), proposed.shippingCity())
                || changed(previous.shippingAddress(), proposed.shippingAddress());
    }

    private static boolean changed(String previous, String proposed) {
        return previous != null && proposed != null && !previous.equals(proposed);
    }

    private static String comparablePhone(String value) {
        // Treat formatting/local-prefix normalization as the same delivery field,
        // including quotes persisted before this fix. Invalid values stay distinct.
        if (value == null || !value.matches("[+0-9\\s().-]+")) return value;
        String normalized = PhoneNumberUtils.normalize(value);
        return PhoneNumberUtils.isValid(normalized) ? normalized : value;
    }

    private static boolean addedDelivery(WhatsAppPurchaseService.Delivery previous,
                                         WhatsAppPurchaseService.Delivery proposed) {
        if (previous == null) return false;
        return fieldAdded(previous.deliveryName(), proposed.deliveryName())
                || fieldAdded(previous.deliveryPhone(), proposed.deliveryPhone())
                || fieldAdded(previous.shippingCity(), proposed.shippingCity())
                || fieldAdded(previous.shippingAddress(), proposed.shippingAddress());
    }

    private static boolean fieldAdded(String previous, String proposed) {
        return previous == null && proposed != null;
    }

    private static WhatsAppPurchaseService.Delivery mergeDelivery(WhatsAppPurchaseService.Delivery previous,
                                                                  WhatsAppPurchaseService.Delivery proposed) {
        if (previous == null) return proposed;
        return new WhatsAppPurchaseService.Delivery(
                proposed.deliveryName() == null ? previous.deliveryName() : proposed.deliveryName(),
                proposed.deliveryPhone() == null ? previous.deliveryPhone() : proposed.deliveryPhone(),
                proposed.shippingCity() == null ? previous.shippingCity() : proposed.shippingCity(),
                proposed.shippingAddress() == null ? previous.shippingAddress() : proposed.shippingAddress());
    }

    private static List<WhatsAppPurchaseService.QuoteItem> quoteItems(OrderItemPreparationService.PreparedOrder prepared) {
        return prepared.items().stream().map(item -> new WhatsAppPurchaseService.QuoteItem(
                item.productId(), item.productName(), item.quantity(),
                money(item.catalogPrice()), money(item.agreedUnitPrice()),
                money(item.discountAmount()), money(item.total()))).toList();
    }

    private static String money(BigDecimal value) {
        return value.setScale(2, RoundingMode.UNNECESSARY).toPlainString();
    }

    private static String summary(List<WhatsAppPurchaseService.QuoteItem> items, BigDecimal discount, BigDecimal total) {
        StringBuilder text = new StringBuilder("هادي الطلبية ديالك:\n\n");
        for (var item : items) {
            text.append("• ").append(item.productName()).append("\n  الكمية: ").append(item.quantity())
                    .append(" — الثمن للوحدة: ").append(displayAmount(new BigDecimal(item.unitPrice()))).append(" درهم\n\n");
        }
        if (discount.signum() > 0) text.append("التخفيض: ").append(displayAmount(discount)).append(" درهم\n");
        String summary = text.append("المجموع: ").append(displayAmount(total))
                .append(" درهم\n\nواش كتأكد هاد الطلبية؟").toString();
        if (summary.getBytes(StandardCharsets.UTF_8).length > 4000
                || !summary.equals(CustomerMessageSanitizer.forCustomer(summary))) {
            throw WhatsAppPurchaseStore.rejected("PURCHASE_SUMMARY_LIMIT");
        }
        return summary;
    }

    private static String displayAmount(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }
}
