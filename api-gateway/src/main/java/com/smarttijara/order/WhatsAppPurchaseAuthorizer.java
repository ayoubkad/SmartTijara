package com.smarttijara.order;

import com.smarttijara.conversation.Conversation;
import com.smarttijara.conversation.ConversationService;
import com.smarttijara.conversation.MessageClassifier;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

@Slf4j(topic = "com.smarttijara.order.WhatsAppPurchaseService")
final class WhatsAppPurchaseAuthorizer {
    private static final List<String> VALID_REVIEW_DECISIONS = List.of("APPROVE", "CONTINUE", "INVALIDATE", "CANCEL", "UNCLEAR");
    private static final List<String> REVOKE_DECISIONS = List.of("INVALIDATE", "CANCEL", "UNCLEAR");

    private final WhatsAppPurchaseStore store;
    private final StringRedisTemplate redis;
    private final Clock clock;

    WhatsAppPurchaseAuthorizer(WhatsAppPurchaseStore store, StringRedisTemplate redis, Clock clock) {
        this.store = store;
        this.redis = redis;
        this.clock = clock;
    }

    record CustomerSourceCommand(UUID sellerId, UUID conversationId, long epoch, String messageId,
                                 String text, Instant occurredAt, Instant receivedAt) {}

    record PurchaseResponseContext(WhatsAppPurchaseService.State state, WhatsAppPurchaseService.Source source,
                                   String reason, UUID sellerId, UUID conversationId) {}

    void recordCustomerSource(CustomerSourceCommand cmd) {
        Conversation conversation = store.owned(cmd.sellerId(), cmd.conversationId());
        String participantHash = WhatsAppPurchaseStore.participantHash(conversation);
        WhatsAppPurchaseService.State state = stateForEpoch(
                store.read(cmd.sellerId(), cmd.conversationId()), participantHash, cmd.epoch());
        validateCustomerSourceCommand(cmd);
        if (containsSourceMessage(state, cmd.messageId())) return;
        Instant now = Instant.now(clock);
        boolean plausible = isPlausibleOccurredAt(cmd.occurredAt(), now);
        boolean eligible = isSourceEligible(cmd, state, plausible, now);
        List<WhatsAppPurchaseService.Source> sources = appendBoundedSource(state, cmd, eligible, now);
        Instant watermark = nextWatermark(state, cmd.occurredAt(), plausible);
        store.write(cmd.sellerId(), cmd.conversationId(), new WhatsAppPurchaseService.State(
                "WHATSAPP", participantHash, cmd.epoch(), state.sequence() + 1, watermark,
                List.copyOf(sources), state.purchase()));
    }

    private static WhatsAppPurchaseService.State stateForEpoch(WhatsAppPurchaseService.State prior,
                                                               String participantHash, long epoch) {
        if (prior.epoch() == epoch && participantHash.equals(prior.participantHash())) return prior;
        return new WhatsAppPurchaseService.State(
                "WHATSAPP", participantHash, epoch, prior.sequence(), prior.latestOccurredAt(), List.of(), null);
    }

    private static void validateCustomerSourceCommand(CustomerSourceCommand cmd) {
        if (!StringUtils.hasText(cmd.messageId()) || cmd.messageId().length() > 512) {
            throw WhatsAppPurchaseStore.rejected("PURCHASE_INVALID_SOURCE");
        }
        if (cmd.text() == null) throw WhatsAppPurchaseStore.rejected("PURCHASE_INVALID_SOURCE");
        if (cmd.epoch() < 0) throw WhatsAppPurchaseStore.rejected("PURCHASE_INVALID_SOURCE");
    }

    private static boolean containsSourceMessage(WhatsAppPurchaseService.State state, String messageId) {
        return state.sources().stream().anyMatch(source -> messageId.equals(source.messageId()));
    }

    private static boolean isPlausibleOccurredAt(Instant occurredAt, Instant now) {
        if (occurredAt == null || occurredAt.isAfter(now.plusSeconds(5))) return false;
        return !occurredAt.isBefore(now.minus(WhatsAppQuoteEvaluator.LIFETIME));
    }

    private static boolean isWithinReceivedWindow(Instant receivedAt, Instant now) {
        if (receivedAt == null || receivedAt.isAfter(now)) return false;
        return !receivedAt.isBefore(now.minus(WhatsAppQuoteEvaluator.LIFETIME));
    }

    private static boolean isSourceEligible(CustomerSourceCommand cmd, WhatsAppPurchaseService.State state,
                                            boolean plausible, Instant now) {
        if (!plausible || exceedsMaxTextBytes(cmd.text())) return false;
        if (!isWithinReceivedWindow(cmd.receivedAt(), now)) return false;
        return isStrictlyAfterWatermark(cmd.occurredAt(), state.latestOccurredAt());
    }

    private static boolean exceedsMaxTextBytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8).length > 4000;
    }

    private static boolean isStrictlyAfterWatermark(Instant occurredAt, Instant watermark) {
        return watermark == null || occurredAt.isAfter(watermark);
    }

    private static List<WhatsAppPurchaseService.Source> appendBoundedSource(
            WhatsAppPurchaseService.State state, CustomerSourceCommand cmd, boolean eligible, Instant now) {
        List<WhatsAppPurchaseService.Source> sources = new ArrayList<>(state.sources());
        Instant effectiveReceivedAt = cmd.receivedAt() == null ? now : cmd.receivedAt();
        sources.add(new WhatsAppPurchaseService.Source(
                state.sequence() + 1, cmd.messageId(), bounded(cmd.text(), 4000),
                cmd.occurredAt(), effectiveReceivedAt, eligible));
        if (sources.size() > WhatsAppPurchaseStore.SOURCE_LIMIT) {
            return new ArrayList<>(sources.subList(sources.size() - WhatsAppPurchaseStore.SOURCE_LIMIT, sources.size()));
        }
        return sources;
    }

    private static Instant nextWatermark(WhatsAppPurchaseService.State state, Instant occurredAt, boolean plausible) {
        if (!plausible) return state.latestOccurredAt();
        if (state.latestOccurredAt() == null || occurredAt.isAfter(state.latestOccurredAt())) return occurredAt;
        return state.latestOccurredAt();
    }

    WhatsAppPurchaseService.Response context(WhatsAppPurchaseService.ContextRequest request) {
        WhatsAppPurchaseService.State state = proof(request);
        WhatsAppPurchaseService.Purchase purchase = state.purchase();
        if (store.isExpiredUnconsumedPurchase(purchase)) {
            WhatsAppPurchaseService.State expired = WhatsAppPurchaseStore.withPurchase(state, null);
            store.write(request.sellerId(), request.conversationId(), expired);
            return store.buildResponse(new PurchaseResponseContext(
                    expired, WhatsAppPurchaseStore.latest(expired), "PURCHASE_EXPIRED",
                    request.sellerId(), request.conversationId()));
        }
        return store.buildResponse(new PurchaseResponseContext(
                state, WhatsAppPurchaseStore.latest(state), null, request.sellerId(), request.conversationId()));
    }

    WhatsAppPurchaseService.Response review(WhatsAppPurchaseService.ReviewRequest request) {
        WhatsAppPurchaseService.State state = proof(request.context());
        WhatsAppPurchaseService.Purchase purchase = store.requirePurchase(
                state, request.purchaseId(), request.fingerprint());
        if (isTerminalStatus(purchase.status())) {
            return store.buildResponse(new PurchaseResponseContext(
                    state, WhatsAppPurchaseStore.latest(state), "PURCHASE_" + purchase.status(),
                    request.sellerId(), request.conversationId()));
        }
        validateReviewDecision(request.decision());
        log.info("event=WA_PURCHASE_REVIEW_PROPOSED state={} decision={} source_sequence={} reviewed_sequence={} quote_presented={}",
                purchase.status(), request.decision(), WhatsAppPurchaseStore.latest(state).sequence(),
                purchase.reviewedSequence(), purchase.presentedAt() != null);
        WhatsAppPurchaseService.Source source = resolveReviewSource(state, purchase, request);
        validateReviewEligibility(request.decision(), source, purchase);
        WhatsAppPurchaseService.State next = applyReviewTransition(state, purchase, source, request.decision());
        store.write(request.sellerId(), request.conversationId(), next);
        log.info("event=WA_PURCHASE_REVIEW_STORED state_before={} state_after={} decision={} source_sequence={}",
                purchase.status(), next.purchase().status(), request.decision(), source.sequence());
        String reason = "APPROVED".equals(next.purchase().status()) ? null : "PURCHASE_CONFIRMATION_REQUIRED";
        return store.buildResponse(new PurchaseResponseContext(
                next, WhatsAppPurchaseStore.latest(state), reason, request.sellerId(), request.conversationId()));
    }

    private static boolean isTerminalStatus(String status) {
        return "CONSUMED".equals(status) || "CANCELLED".equals(status);
    }

    private static void validateReviewDecision(String decision) {
        if (!VALID_REVIEW_DECISIONS.contains(decision)) {
            throw WhatsAppPurchaseStore.rejected("PURCHASE_INVALID_DECISION");
        }
    }

    private static WhatsAppPurchaseService.Source resolveReviewSource(
            WhatsAppPurchaseService.State state, WhatsAppPurchaseService.Purchase purchase,
            WhatsAppPurchaseService.ReviewRequest request) {
        List<WhatsAppPurchaseService.Source> pendingSources = WhatsAppPurchaseStore.pending(state);
        String target = StringUtils.hasText(request.reviewSourceMessageId())
                ? request.reviewSourceMessageId() : request.sourceMessageId();
        boolean revoke = REVOKE_DECISIONS.contains(request.decision());
        WhatsAppPurchaseService.Source latestSource = WhatsAppPurchaseStore.latest(state);
        WhatsAppPurchaseService.Source source = selectCandidateSource(pendingSources, latestSource, purchase, revoke);
        if (source == null || !target.equals(source.messageId())) {
            throw WhatsAppPurchaseStore.rejected("PURCHASE_SOURCE_GAP");
        }
        if (!isValidReviewSequence(source, purchase, latestSource, revoke)) {
            throw WhatsAppPurchaseStore.rejected("PURCHASE_SOURCE_GAP");
        }
        return source;
    }

    private static boolean isValidReviewSequence(WhatsAppPurchaseService.Source source,
                                                 WhatsAppPurchaseService.Purchase purchase,
                                                 WhatsAppPurchaseService.Source latestSource,
                                                 boolean revoke) {
        if (source.sequence() == purchase.reviewedSequence() + 1) return true;
        return revoke && isLatestReviewedSequence(source, purchase, latestSource);
    }

    private static boolean isLatestReviewedSequence(WhatsAppPurchaseService.Source source,
                                                    WhatsAppPurchaseService.Purchase purchase,
                                                    WhatsAppPurchaseService.Source latestSource) {
        return source.sequence() == purchase.reviewedSequence() && source.sequence() == latestSource.sequence();
    }

    private static WhatsAppPurchaseService.Source selectCandidateSource(
            List<WhatsAppPurchaseService.Source> pendingSources, WhatsAppPurchaseService.Source latestSource,
            WhatsAppPurchaseService.Purchase purchase, boolean revoke) {
        if (pendingSources.isEmpty()) {
            return (revoke && latestSource.sequence() == purchase.reviewedSequence()) ? latestSource : null;
        }
        return pendingSources.getFirst();
    }

    private static void validateReviewEligibility(String decision, WhatsAppPurchaseService.Source source,
                                                WhatsAppPurchaseService.Purchase purchase) {
        if ("APPROVE".equals(decision) && !isApprovalTimingEligible(source, purchase)) {
            throw WhatsAppPurchaseStore.rejected("PURCHASE_APPROVAL_NOT_ELIGIBLE");
        }
        if (!source.eligible() && !REVOKE_DECISIONS.contains(decision)) {
            throw WhatsAppPurchaseStore.rejected("PURCHASE_STALE_SOURCE");
        }
    }

    private static boolean isApprovalTimingEligible(WhatsAppPurchaseService.Source source,
                                                    WhatsAppPurchaseService.Purchase purchase) {
        if (!source.eligible() || purchase.presentedAt() == null) return false;
        if (source.occurredAt() == null || !source.occurredAt().isAfter(purchase.presentedAt())) return false;
        return source.receivedAt() != null && source.receivedAt().isAfter(purchase.presentedAt());
    }

    private static WhatsAppPurchaseService.State applyReviewTransition(
            WhatsAppPurchaseService.State state, WhatsAppPurchaseService.Purchase purchase,
            WhatsAppPurchaseService.Source source, String decision) {
        String status = nextReviewStatus(decision, purchase.status());
        String approval = nextApprovalMessageId(status, decision, source, purchase);
        Instant presentedAt = ("INVALIDATE".equals(decision) || "UNCLEAR".equals(decision)) ? null : purchase.presentedAt();
        var nextPurchase = new WhatsAppPurchaseService.Purchase(
                purchase.purchaseId(), purchase.fingerprint(), purchase.items(),
                purchase.subtotal(), purchase.discount(), purchase.total(), purchase.summary(),
                purchase.createdAt(), presentedAt, status, approval, source.sequence(),
                purchase.delivery(), purchase.orderId());
        return WhatsAppPurchaseStore.withPurchase(state, nextPurchase);
    }

    private static String nextReviewStatus(String decision, String currentStatus) {
        return switch (decision) {
            case "APPROVE" -> "APPROVED";
            case "CONTINUE" -> currentStatus;
            case "CANCEL" -> "CANCELLED";
            default -> "QUOTED";
        };
    }

    private static String nextApprovalMessageId(String nextStatus, String decision,
                                                WhatsAppPurchaseService.Source source,
                                                WhatsAppPurchaseService.Purchase purchase) {
        if (!"APPROVED".equals(nextStatus)) return null;
        return "APPROVE".equals(decision) ? source.messageId() : purchase.approvalSourceMessageId();
    }

    void summarySent(UUID sellerId, UUID conversationId, String text) {
        store.owned(sellerId, conversationId);
        WhatsAppPurchaseService.State state = store.read(sellerId, conversationId);
        WhatsAppPurchaseService.Purchase purchase = state.purchase();
        if (purchase == null || !"QUOTED".equals(purchase.status())) return;
        boolean exact = purchase.summary().equals(text);
        log.info("event=WA_PURCHASE_PRESENTATION state={} source_sequence={} canonical_equal={}",
                purchase.status(), WhatsAppPurchaseStore.latest(state).sequence(), exact);
        if (!exact && purchase.presentedAt() == null) return;
        var next = new WhatsAppPurchaseService.Purchase(
                purchase.purchaseId(), purchase.fingerprint(), purchase.items(), purchase.subtotal(),
                purchase.discount(), purchase.total(), purchase.summary(), purchase.createdAt(),
                exact ? Instant.now(clock) : null, exact ? purchase.status() : "QUOTED",
                null, purchase.reviewedSequence(), purchase.delivery(), null);
        store.write(sellerId, conversationId, WhatsAppPurchaseStore.withPurchase(state, next));
    }

    boolean replyCurrent(UUID sellerId, UUID conversationId, String sourceMessageId) {
        Conversation conversation = store.owned(sellerId, conversationId);
        WhatsAppPurchaseService.State state = store.read(sellerId, conversationId);
        if (sourceMessageId == null || state.sources().isEmpty()) return false;
        return sourceMessageId.equals(WhatsAppPurchaseStore.latest(state).messageId())
                && WhatsAppPurchaseStore.participantHash(conversation).equals(state.participantHash());
    }

    OrderDTOs.CreateOrderRequest authorize(OrderDTOs.CreateOrderRequest request,
                                           OrderItemPreparationService pricing,
                                           WhatsAppQuoteEvaluator evaluator) {
        validateSourcePresence(request.sellerId(), request.conversationId(), request.aiEpoch(), request.sourceMessageId());
        Conversation conversation = store.owned(request.sellerId(), request.conversationId());
        WhatsAppPurchaseService.State state = store.read(request.sellerId(), request.conversationId());
        WhatsAppPurchaseService.Purchase purchase = store.requirePurchase(
                state, request.purchaseId(), request.purchaseFingerprint());
        if ("CONSUMED".equals(purchase.status())) {
            return authorizeConsumedPurchase(request, conversation, state, purchase);
        }
        state = proof(new WhatsAppPurchaseService.ContextRequest(
                request.sellerId(), request.conversationId(), request.sourceMessageId(), request.aiEpoch()));
        validateApprovedPurchase(state, purchase);
        var supplied = new WhatsAppPurchaseService.Delivery(
                WhatsAppQuoteEvaluator.trim(request.deliveryName()), WhatsAppQuoteEvaluator.trim(request.deliveryPhone()),
                WhatsAppQuoteEvaluator.trim(request.shippingCity()), WhatsAppQuoteEvaluator.trim(request.shippingAddress()));
        if (WhatsAppQuoteEvaluator.changedExistingDelivery(purchase.delivery(), supplied)) {
            throw WhatsAppPurchaseStore.rejected("PURCHASE_DELIVERY_CHANGED");
        }
        var prepared = pricing.prepare(request.sellerId(), request.getEffectiveItems(),
                OrderItemPreparationService.CatalogRequirement.REQUIRE_PRODUCT_ID);
        if (!purchase.fingerprint().equals(evaluator.fingerprint(prepared))) {
            throw WhatsAppPurchaseStore.rejected("PURCHASE_PRICE_OR_BASKET_CHANGED");
        }
        return WhatsAppQuoteEvaluator.canonical(request, purchase);
    }

    private OrderDTOs.CreateOrderRequest authorizeConsumedPurchase(
            OrderDTOs.CreateOrderRequest request, Conversation conversation,
            WhatsAppPurchaseService.State state, WhatsAppPurchaseService.Purchase purchase) {
        if (!hasMatchingConsumedState(request, conversation, state, purchase)) {
            throw WhatsAppPurchaseStore.rejected("PURCHASE_CONSUMED");
        }
        if (!store.hasConsumedOrder(request.sellerId(), request.conversationId(), purchase)) {
            throw WhatsAppPurchaseStore.rejected("PURCHASE_CONSUMED");
        }
        return WhatsAppQuoteEvaluator.canonical(request, purchase);
    }

    private static boolean hasMatchingConsumedState(
            OrderDTOs.CreateOrderRequest request, Conversation conversation,
            WhatsAppPurchaseService.State state, WhatsAppPurchaseService.Purchase purchase) {
        if (!WhatsAppPurchaseStore.participantHash(conversation).equals(state.participantHash())) return false;
        if (state.epoch() != request.aiEpoch() || purchase.orderId() == null) return false;
        return containsSourceMessage(state, request.sourceMessageId());
    }

    private static void validateApprovedPurchase(WhatsAppPurchaseService.State state,
                                                 WhatsAppPurchaseService.Purchase purchase) {
        if (!"APPROVED".equals(purchase.status()) || purchase.approvalSourceMessageId() == null) {
            throw WhatsAppPurchaseStore.rejected("PURCHASE_CONFIRMATION_REQUIRED");
        }
        if (purchase.reviewedSequence() != state.sequence() || !WhatsAppPurchaseStore.latest(state).eligible()) {
            throw WhatsAppPurchaseStore.rejected("PURCHASE_CONFIRMATION_REQUIRED");
        }
    }

    void verifyPrepared(OrderDTOs.CreateOrderRequest request,
                        OrderItemPreparationService.PreparedOrder prepared,
                        WhatsAppQuoteEvaluator evaluator) {
        WhatsAppPurchaseService.State state = store.read(request.sellerId(), request.conversationId());
        WhatsAppPurchaseService.Purchase purchase = store.requirePurchase(
                state, request.purchaseId(), request.purchaseFingerprint());
        if (!purchase.fingerprint().equals(evaluator.fingerprint(prepared))) {
            throw WhatsAppPurchaseStore.rejected("PURCHASE_PRICE_OR_BASKET_CHANGED");
        }
    }

    void consume(OrderDTOs.CreateOrderRequest request, OrderDTOs.OrderResponse receipt) {
        if (!request.sellerId().equals(receipt.sellerId()) || !request.conversationId().equals(receipt.conversationId())) {
            throw WhatsAppPurchaseStore.rejected("PURCHASE_OWNER_MISMATCH");
        }
        WhatsAppPurchaseService.State state = store.read(request.sellerId(), request.conversationId());
        WhatsAppPurchaseService.Purchase purchase = store.requirePurchase(
                state, request.purchaseId(), request.purchaseFingerprint());
        if (purchase.orderId() != null && !purchase.orderId().equals(receipt.id())) {
            throw WhatsAppPurchaseStore.rejected("PURCHASE_CONSUMED");
        }
        var next = new WhatsAppPurchaseService.Purchase(
                purchase.purchaseId(), purchase.fingerprint(), purchase.items(), purchase.subtotal(),
                purchase.discount(), purchase.total(), purchase.summary(), purchase.createdAt(), purchase.presentedAt(),
                "CONSUMED", purchase.approvalSourceMessageId(), purchase.reviewedSequence(), purchase.delivery(), receipt.id());
        store.write(request.sellerId(), request.conversationId(), WhatsAppPurchaseStore.withPurchase(state, next));
    }

    WhatsAppPurchaseService.State proof(WhatsAppPurchaseService.ContextRequest request) {
        validateSourcePresence(request.sellerId(), request.conversationId(), request.aiEpoch(), request.sourceMessageId());
        Conversation conversation = store.owned(request.sellerId(), request.conversationId());
        verifyConversationActiveAndEpoch(conversation, request);
        WhatsAppPurchaseService.State state = store.read(request.sellerId(), request.conversationId());
        verifyStateFreshness(conversation, state, request);
        return state;
    }

    private static void validateSourcePresence(UUID sellerId, UUID conversationId, Long aiEpoch, String sourceMessageId) {
        if (sellerId == null || conversationId == null) {
            throw WhatsAppPurchaseStore.rejected("PURCHASE_SOURCE_REQUIRED");
        }
        if (!StringUtils.hasText(sourceMessageId)) {
            throw WhatsAppPurchaseStore.rejected("PURCHASE_SOURCE_REQUIRED");
        }
        assertNonNegativeEpoch(aiEpoch);
    }

    private static void assertNonNegativeEpoch(Long aiEpoch) {
        if (aiEpoch == null || aiEpoch < 0) {
            throw WhatsAppPurchaseStore.rejected("PURCHASE_SOURCE_REQUIRED");
        }
    }

    private void verifyConversationActiveAndEpoch(Conversation conversation, WhatsAppPurchaseService.ContextRequest request) {
        if (!List.of(MessageClassifier.AI_HANDLING, MessageClassifier.HOT_LEAD).contains(conversation.getStatus())) {
            throw WhatsAppPurchaseStore.rejected("CHECKOUT_STATE_CHANGED");
        }
        long current = readCurrentAiEpoch(request.sellerId(), request.conversationId());
        if (current != request.aiEpoch()) {
            throw WhatsAppPurchaseStore.rejected("CHECKOUT_STATE_CHANGED");
        }
    }

    private long readCurrentAiEpoch(UUID sellerId, UUID conversationId) {
        try {
            String raw = redis.opsForValue().get(ConversationService.whatsAppAiEpochKey(sellerId, conversationId));
            return raw == null ? 0 : Long.parseLong(raw);
        } catch (ResponseStatusException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw WhatsAppPurchaseStore.rejected("PURCHASE_STATE_UNAVAILABLE");
        }
    }

    private void verifyStateFreshness(Conversation conversation, WhatsAppPurchaseService.State state,
                                      WhatsAppPurchaseService.ContextRequest request) {
        if (!matchesConversationState(conversation, state, request)) {
            throw WhatsAppPurchaseStore.rejected("PURCHASE_STALE_SOURCE");
        }
        if (WhatsAppPurchaseStore.latest(state).receivedAt().isBefore(
                Instant.now(clock).minus(WhatsAppQuoteEvaluator.LIFETIME))) {
            throw WhatsAppPurchaseStore.rejected("PURCHASE_EXPIRED");
        }
    }

    private static boolean matchesConversationState(Conversation conversation, WhatsAppPurchaseService.State state,
                                                  WhatsAppPurchaseService.ContextRequest request) {
        if (!WhatsAppPurchaseStore.participantHash(conversation).equals(state.participantHash())) return false;
        if (state.epoch() != request.aiEpoch() || state.sources().isEmpty()) return false;
        return request.sourceMessageId().equals(WhatsAppPurchaseStore.latest(state).messageId());
    }

    private static String bounded(String value, int maximum) {
        StringBuilder result = new StringBuilder();
        int bytes = 0;
        for (int offset = 0; offset < value.length();) {
            int codePoint = value.codePointAt(offset);
            String character = new String(Character.toChars(codePoint));
            int length = character.getBytes(StandardCharsets.UTF_8).length;
            if (bytes + length > maximum) break;
            result.append(character);
            bytes += length;
            offset += Character.charCount(codePoint);
        }
        return result.toString();
    }
}
