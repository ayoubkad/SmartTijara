package com.smarttijara.order;

import com.smarttijara.conversation.Conversation;
import com.smarttijara.order.CheckoutContextService.ContextResponse;
import com.smarttijara.order.CheckoutContextService.OrderCommand;
import com.smarttijara.order.CheckoutContextService.PurchaseEvidence;
import java.math.BigDecimal;
import java.text.Normalizer;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

/** Internal value objects and pure domain helpers shared across checkout orchestration components. */
@Slf4j
final class CheckoutModels {
    static final int MAX_PURCHASE_SOURCES = 200;
    static final Pattern NEW_PURCHASE = Pattern.compile(
            "(?:\\b(?:new|another|separate|independent)\\s+order\\b|\\b(?:nouvelle|autre)\\s+commande\\b|"
                    + "\\bcommande\\s+(?:nouvelle|separee|independante|jdida)\\b|طلب(?:ية)?\\s+(?:جديد(?:ة)?|اخر|اخري|مستقل(?:ة)?))");

    private CheckoutModels() {}

    record Approval(UUID checkoutId, UUID summaryRequestId, long recapId, UUID requestId,
            String sourceMessageId, List<Long> sourceIds, UUID integrationId, long generation) {}

    record Draft(UUID checkoutId, UUID integrationId, long generation, UUID summaryRequestId,
            long intakeStart, long sourceCutoff, String summary, OrderCommand command, Instant createdAt, UUID orderId,
            Instant cancelledAt, List<OrderItemPreparationService.CatalogPriceSnapshot> catalogPrices,
            Approval approval, List<Long> approvedSourceIds, Instant consumedAt, PurchaseEvidence purchaseEvidence,
            List<Long> reviewedSourceIds) {
        @Override public String toString() { return "CheckoutDraft[id=" + checkoutId + "]"; }
    }

    record Source(long id, String text, boolean semantic, Instant occurredAt) {}

    record PurchaseSource(long id, String messageId) {}

    record PurchaseWindow(PurchaseEvidence evidence, long intakeStart, boolean recovered) {}

    record PurchaseBoundary(Instant instant, long sourceCutoff, boolean recovered) {}

    record SummarySpec(OrderCommand command, BigDecimal total, String language) {}

    record Proof(Conversation conversation, List<Source> sources, String accountId, long generation,
            Instant integrationUpdatedAt, UUID requestId) {
        long cutoff() { return sources.stream().mapToLong(Source::id).max().orElseThrow(); }
        Instant occurredCutoff() { return sources.stream().map(Source::occurredAt).max(Instant::compareTo).orElseThrow(); }
        boolean newPurchase() {
            return sources.stream()
                    .filter(Source::semantic)
                    .anyMatch(source -> NEW_PURCHASE.matcher(normalizeConfirmation(source.text())).find());
        }
    }

    record StageEvent(String event, UUID sellerId, UUID conversationId, UUID requestId, UUID checkoutId, String result) {}

    static List<Long> sourceIds(Proof proof) {
        return proof.sources().stream().map(Source::id).toList();
    }

    static List<Long> approvedSources(Draft draft) {
        return draft.approvedSourceIds() == null ? List.of() : draft.approvedSourceIds();
    }

    static List<Long> reviewedSources(Draft draft) {
        return draft.reviewedSourceIds() == null ? List.of() : draft.reviewedSourceIds();
    }

    static boolean validPurchaseEvidence(PurchaseEvidence evidence) {
        if (evidence == null || evidence.previousCheckoutId() == null) {
            return false;
        }
        return hasValidSourceMessageIds(evidence.sourceMessageIds());
    }

    private static boolean hasValidSourceMessageIds(List<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return false;
        }
        if (ids.size() > MAX_PURCHASE_SOURCES) {
            return false;
        }
        if (!ids.stream().allMatch(id -> StringUtils.hasText(id) && id.length() <= 512)) {
            return false;
        }
        return ids.stream().distinct().count() == ids.size();
    }

    static ContextResponse awaitingConfirmation(Draft draft, String reason) {
        return new ContextResponse("AWAITING_CONFIRMATION", draft.checkoutId(), draft.command(), draft.summary(), null,
                reason, draft.summaryRequestId(), false, null, null);
    }

    static String normalizeConfirmation(String value) {
        return Normalizer.normalize(value == null ? "" : value, Normalizer.Form.NFKD).toLowerCase(Locale.ROOT)
                .replaceAll("[\\p{M}\\u0640]", "").replace('أ', 'ا').replace('إ', 'ا').replace('آ', 'ا')
                .replaceAll("[\\p{P}\\p{S}]", " ").strip().replaceAll("\\s+", " ");
    }

    static String summary(SummarySpec spec) {
        OrderCommand command = spec.command();
        String items = String.join("\n", command.items().stream().map(item -> "• " + item.productName() + " × " + item.quantity()
                + " — " + item.agreedUnitPrice().toPlainString() + " MAD").toList());
        String masked = "••••" + command.deliveryPhone().substring(command.deliveryPhone().length() - 4);
        String total = spec.total().toPlainString();
        if ("ar".equals(spec.language())) {
            return "ملخص الطلب قبل التأكيد:\n" + items + "\nالمجموع: " + total
                    + " MAD\nالاسم: " + command.deliveryName() + "\nالهاتف: " + masked + "\nالمدينة: " + command.shippingCity()
                    + "\nالعنوان: " + command.shippingAddress() + "\nواش نأكد ليك هاد الطلب؟";
        }
        if ("en".equals(spec.language())) {
            return "Please review your order:\n" + items + "\nTotal: " + total
                    + " MAD\nName: " + command.deliveryName() + "\nPhone: " + masked + "\nCity: " + command.shippingCity()
                    + "\nAddress: " + command.shippingAddress() + "\nDo you confirm this order?";
        }
        return "Récapitulatif avant confirmation :\n" + items + "\nTotal : " + total
                + " MAD\nNom : " + command.deliveryName() + "\nTéléphone : " + masked + "\nVille : " + command.shippingCity()
                + "\nAdresse : " + command.shippingAddress() + "\nConfirmez-vous cette commande ?";
    }

    static ResponseStatusException rejected(String reason) {
        return new ResponseStatusException(HttpStatus.CONFLICT, reason);
    }

    static void requireField(String value, String reason) {
        if (!StringUtils.hasText(value)) {
            throw rejected(reason);
        }
    }

    static void stage(StageEvent event) {
        log.info("event={} seller_id={} conversation_id={} request_id={} checkout_id={} channel=INSTAGRAM result={}",
                event.event(), event.sellerId(), event.conversationId(), event.requestId(), event.checkoutId(), event.result());
    }
}
