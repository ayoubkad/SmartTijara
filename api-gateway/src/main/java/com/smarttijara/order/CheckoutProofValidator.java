package com.smarttijara.order;

import com.smarttijara.auth.PhoneNumberUtils;
import com.smarttijara.conversation.Conversation;
import com.smarttijara.conversation.ConversationRepository;
import com.smarttijara.conversation.MessageClassifier;
import com.smarttijara.order.CheckoutContextService.ContextRequest;
import com.smarttijara.order.CheckoutContextService.OrderCommand;
import com.smarttijara.order.CheckoutContextService.PrepareRequest;
import com.smarttijara.order.CheckoutContextService.PurchaseEvidence;
import com.smarttijara.order.CheckoutModels.Approval;
import com.smarttijara.order.CheckoutModels.Draft;
import com.smarttijara.order.CheckoutModels.Proof;
import com.smarttijara.order.CheckoutModels.PurchaseBoundary;
import com.smarttijara.order.CheckoutModels.PurchaseSource;
import com.smarttijara.order.CheckoutModels.PurchaseWindow;
import com.smarttijara.order.CheckoutModels.Source;
import com.smarttijara.order.CheckoutModels.StageEvent;
import com.smarttijara.order.CheckoutModels.SummarySpec;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

/** Validates Instagram checkout proofs, purchase windows, phone provenance, and idempotency invariants. */
@Component
@RequiredArgsConstructor
@Slf4j
class CheckoutProofValidator {
    private static final Pattern PHONE_CHARS = Pattern.compile("^[+0-9\\s().-]+$");
    private static final Pattern PHONE_CANDIDATE = Pattern.compile(
            "(?<![\\p{L}0-9])[+]?[0-9][0-9\\h().-]{7,24}[0-9](?![\\p{L}0-9])");
    private static final String PHONE_REFERENCE =
            "(?:\\b(?:phone(?: number)?|telephone|numero|number)\\b|رقم(?:ي|ك)?|هاتف(?:ي|ك)?|نمرتي|نمرة|نميرو)";
    private static final String PHONE_QUALIFIERS =
            "(?:(?:my|the|this|that|old|delivery|contact|mon|ma|le|la|ce|cet|ancien|ancienne|de|du|livraison|l)\\s+){0,5}";
    private static final String PHONE_INVALIDATION =
            "(?:(?<!sans )(?<!without )(?<!not )(?<!don t )(?<!pas )(?<!بلا ما )(?<!لا )"
                    + "(?:\\b(?:chang\\p{L}*|replac\\p{L}*|remplac\\p{L}*)\\b|(?<![\\p{L}\\p{N}])(?:بدل|تبدل|غير)(?![\\p{L}\\p{N}]))"
                    + "|do not use|don t use|n utilise plus|n utilise pas|n utilisez plus|n utilisez pas|ne plus utiliser|ne pas utiliser|ما تستعملش)";
    private static final Pattern PHONE_REUSE_INVALIDATION = Pattern.compile(
            PHONE_INVALIDATION + "\\s+" + PHONE_QUALIFIERS + PHONE_REFERENCE
                    + "|" + PHONE_REFERENCE + "\\s+(?:(?:is|has|been|was|a|ete|est|devenu|هو|ولا)\\s+){0,4}"
                    + "(?:changed|replaced|incorrect|invalid|wrong|change|remplace|invalide|تبدل|تغير|خطا|غلط|ما بقاتش)"
                    + "|\\b(?:new|nouveau|nouvel)\\s+(?:phone number|number|numero)\\b|رقم\\s+(?:جديد|جديدة|اخر|اخرى)");
    private static final Pattern PURCHASE_INTAKE = Pattern.compile(
            "(?:\\b(?:bghit|baghi|bagha|nchri|sifto|sifet|acheter|commander|purchase|buy)\\b|"
                    + "\\b(?:je\\s+(?:veux|voudrais|prends|commande|souhaite)|i\\s+(?:want|would\\s+like))\\b|"
                    + "بغيت|باغي|باغية|بغينا|نشري|سيفط|صيفط|اريد|غادي ناخد)");
    private static final Pattern DARIJA_DELIVERY_INTAKE = Pattern.compile(
            "^(?:صفي|صافي)\\s+عجبني\\s+(?:هاد|هذا)\\s+(?:(?!(?:ما|لا|ماشي)\\s)[\\p{L}\\p{N}]+\\s+){1,12}صفطو\\s+ليا$");

    private final ConversationRepository conversations;
    private final OrderRepository orders;
    private final CheckoutPersistenceSupport store;

    Optional<Order> findOrder(UUID sellerId, UUID orderId) {
        return orders.findBySellerIdAndId(sellerId, orderId);
    }

    Proof proof(ContextRequest request) {
        Conversation conversation = conversations.lockBySellerIdAndId(request.sellerId(), request.conversationId())
                .orElseThrow(() -> CheckoutModels.rejected("CHECKOUT_SOURCE_UNAVAILABLE"));
        if (!isEligibleInstagramConversation(conversation)) {
            throw CheckoutModels.rejected("CHECKOUT_SOURCE_UNAVAILABLE");
        }
        var integration = store.loadConnectedInstagramIntegration(conversation.getIntegrationId(), request.sellerId());
        List<Source> sources = store.loadGeneratingSources(request, conversation.getIntegrationId());
        if (sources.isEmpty() || sources.stream().noneMatch(Source::semantic)) {
            throw CheckoutModels.rejected("CHECKOUT_SOURCE_UNAVAILABLE");
        }
        long latestSourceId = sources.get(sources.size() - 1).id();
        if (store.hasNewerCustomerSource(request.sellerId(), request.conversationId(), latestSourceId)) {
            throw CheckoutModels.rejected("CHECKOUT_SOURCE_SUPERSEDED");
        }
        return new Proof(conversation, sources, (String) integration.get("provider_account_id"),
                ((Number) integration.get("connection_generation")).longValue(),
                ((Timestamp) integration.get("updated_at")).toInstant(), request.requestId());
    }

    private static boolean isEligibleInstagramConversation(Conversation conversation) {
        if (!conversation.isInstagram()) {
            return false;
        }
        String status = conversation.getStatus();
        return MessageClassifier.AI_HANDLING.equals(status) || MessageClassifier.HOT_LEAD.equals(status);
    }

    boolean freshAfterReviewedSources(ContextRequest request, Proof proof, Draft draft) {
        List<Long> reviewed = CheckoutModels.reviewedSources(draft);
        if (reviewed.isEmpty()) {
            return true;
        }
        if (!hasValidReviewedSourceIds(reviewed)) {
            return false;
        }
        List<Instant> timestamps = store.reviewedSourceTimestamps(request, proof.conversation().getIntegrationId(), reviewed);
        if (timestamps.size() != reviewed.size() || timestamps.stream().anyMatch(timestamp -> timestamp == null)) {
            return false;
        }
        Instant boundary = timestamps.stream().max(Instant::compareTo).orElseThrow();
        return proof.sources().stream().allMatch(source -> source.occurredAt().isAfter(boundary));
    }

    private static boolean hasValidReviewedSourceIds(List<Long> reviewed) {
        if (reviewed.size() > CheckoutModels.MAX_PURCHASE_SOURCES) {
            return false;
        }
        if (reviewed.stream().anyMatch(id -> id == null || id <= 0)) {
            return false;
        }
        return reviewed.stream().distinct().count() == reviewed.size();
    }

    boolean matchesApproval(ContextRequest request, Proof proof, Draft draft, long recapId) {
        Approval approval = draft.approval();
        if (approval == null) {
            return false;
        }
        if (!matchesApprovalIds(request, draft, approval, recapId)) {
            return false;
        }
        return matchesApprovalContext(proof, approval);
    }

    private static boolean matchesApprovalIds(ContextRequest request, Draft draft, Approval approval, long recapId) {
        if (recapId != approval.recapId()) {
            return false;
        }
        if (!draft.checkoutId().equals(approval.checkoutId()) || !draft.summaryRequestId().equals(approval.summaryRequestId())) {
            return false;
        }
        return request.requestId().equals(approval.requestId()) && request.sourceMessageId().equals(approval.sourceMessageId());
    }

    private static boolean matchesApprovalContext(Proof proof, Approval approval) {
        if (proof.generation() != approval.generation()) {
            return false;
        }
        return proof.conversation().getIntegrationId().equals(approval.integrationId())
                && CheckoutModels.sourceIds(proof).equals(approval.sourceIds());
    }

    boolean samePreparationSource(ContextRequest request, Proof proof, Draft draft) {
        if (!isOpenPendingDraft(draft)) {
            return false;
        }
        if (!request.requestId().equals(draft.summaryRequestId()) || proof.cutoff() != draft.sourceCutoff()) {
            return false;
        }
        return matchesFreshIntegrationGeneration(draft, proof);
    }

    private static boolean isOpenPendingDraft(Draft draft) {
        if (draft.checkoutId() == null || draft.cancelledAt() != null) {
            return false;
        }
        return draft.approval() == null;
    }

    boolean isReusableDraft(Draft prior, Proof proof) {
        if (prior == null || prior.orderId() != null) {
            return false;
        }
        if (prior.cancelledAt() != null || proof.newPurchase()) {
            return false;
        }
        return matchesFreshIntegrationGeneration(prior, proof);
    }

    private boolean matchesFreshIntegrationGeneration(Draft draft, Proof proof) {
        if (!draft.integrationId().equals(proof.conversation().getIntegrationId()) || draft.generation() != proof.generation()) {
            return false;
        }
        return draft.createdAt().isAfter(store.now().minus(Duration.ofHours(24)));
    }

    boolean needsLegacyRecovery(Draft consumed) {
        if (CheckoutModels.approvedSources(consumed).isEmpty()) {
            return true;
        }
        return consumed.consumedAt() == null && consumed.approval() == null;
    }

    PurchaseWindow purchaseWindow(Proof proof, Draft consumed) {
        verifyConnectionUnchanged(proof, consumed);
        PurchaseBoundary fence = resolvePurchaseBoundary(proof, consumed);
        List<PurchaseSource> sources = loadValidatedWindowSources(proof, consumed, fence);
        PurchaseEvidence evidence = new PurchaseEvidence(consumed.checkoutId(), sources.stream().map(PurchaseSource::messageId).toList());
        if (!CheckoutModels.validPurchaseEvidence(evidence)) {
            throw newPurchaseRejected(proof, consumed, "PURCHASE_WINDOW_UNAVAILABLE");
        }
        if (fence.recovered()) {
            CheckoutModels.stage(new StageEvent("INSTAGRAM_CHECKOUT_SUCCESSOR_RECOVERY", proof.conversation().getSellerId(),
                    proof.conversation().getId(), proof.requestId(), consumed.checkoutId(), "VERIFIED"));
        }
        return new PurchaseWindow(evidence, sources.get(0).id(), fence.recovered());
    }

    private static void verifyConnectionUnchanged(Proof proof, Draft consumed) {
        if (!consumed.integrationId().equals(proof.conversation().getIntegrationId()) || consumed.generation() != proof.generation()) {
            throw CheckoutModels.rejected("CHECKOUT_CONNECTION_CHANGED");
        }
    }

    private List<PurchaseSource> loadValidatedWindowSources(Proof proof, Draft consumed, PurchaseBoundary fence) {
        Instant earliest = earliestWindowBound(fence);
        List<PurchaseSource> sources = store.purchaseWindowSources(proof, fence.sourceCutoff(), earliest, fence.instant());
        if (containsUnboundedSemanticSource(proof, sources)) {
            throw newPurchaseRejected(proof, consumed, "PURCHASE_SOURCE_OUTSIDE_WINDOW");
        }
        return sources;
    }

    private Instant earliestWindowBound(PurchaseBoundary fence) {
        Instant windowFloor = store.now().minus(Duration.ofMinutes(5));
        if (fence.recovered() && fence.instant().isBefore(windowFloor)) {
            return windowFloor;
        }
        return fence.instant();
    }

    private static boolean containsUnboundedSemanticSource(Proof proof, List<PurchaseSource> sources) {
        return proof.sources().stream()
                .filter(Source::semantic)
                .anyMatch(source -> sources.stream().noneMatch(candidate -> candidate.id() == source.id()));
    }

    private PurchaseBoundary resolvePurchaseBoundary(Proof proof, Draft consumed) {
        if (needsLegacyRecovery(consumed)) {
            return legacyPurchaseBoundary(proof, consumed);
        }
        long previousApprovalCutoff = CheckoutModels.approvedSources(consumed).stream().mapToLong(Long::longValue).max()
                .orElseThrow(() -> newPurchaseRejected(proof, consumed, "PREVIOUS_APPROVAL_UNAVAILABLE"));
        return new PurchaseBoundary(consumptionBoundary(proof, consumed), previousApprovalCutoff, false);
    }

    private PurchaseBoundary legacyPurchaseBoundary(Proof proof, Draft consumed) {
        Order order = orders.findBySellerIdAndId(proof.conversation().getSellerId(), consumed.orderId())
                .orElseThrow(() -> CheckoutModels.rejected("CHECKOUT_RECEIPT_INVALID"));
        Instant now = store.now();
        if (!isValidLegacyOrderRecord(proof, consumed, order, now)) {
            throw newPurchaseRejected(proof, consumed, "LEGACY_ORDER_UNVERIFIABLE");
        }
        List<PurchaseBoundary> markers = store.legacyBoundaryMarkers(proof, consumed, order.getCreatedAt(), now);
        if (markers.isEmpty()) {
            throw newPurchaseRejected(proof, consumed, "LEGACY_BOUNDARY_UNAVAILABLE");
        }
        PurchaseBoundary marker = markers.get(0);
        Instant boundary = consumed.consumedAt() != null && consumed.consumedAt().isAfter(marker.instant())
                ? consumed.consumedAt() : marker.instant();
        return new PurchaseBoundary(boundary, marker.sourceCutoff(), true);
    }

    private static boolean isValidLegacyOrderRecord(Proof proof, Draft consumed, Order order, Instant now) {
        if (!matchesLegacyOrderOwner(proof, order) || !hasValidLegacyIdempotencyKey(consumed, order)) {
            return false;
        }
        return hasValidLegacyTimestamps(consumed, order, now) && hasValidLegacyIntakeBounds(consumed);
    }

    private static boolean matchesLegacyOrderOwner(Proof proof, Order order) {
        return proof.conversation().getSellerId().equals(order.getSellerId())
                && proof.conversation().getId().equals(order.getConversationId())
                && order.getStatus() == OrderStatus.CONFIRMED;
    }

    private static boolean hasValidLegacyIdempotencyKey(Draft consumed, Order order) {
        if (consumed.checkoutId() == null || consumed.command() == null) {
            return false;
        }
        String expectedKey = "checkout:" + consumed.checkoutId();
        return expectedKey.equals(order.getIdempotencyKey()) && expectedKey.equals(consumed.command().idempotencyKey());
    }

    private static boolean hasValidLegacyTimestamps(Draft consumed, Order order, Instant now) {
        if (consumed.createdAt() == null || order.getCreatedAt() == null) {
            return false;
        }
        if (consumed.createdAt().isAfter(order.getCreatedAt()) || order.getCreatedAt().isAfter(now)) {
            return false;
        }
        if (consumed.consumedAt() == null) {
            return true;
        }
        return !consumed.consumedAt().isBefore(order.getCreatedAt()) && !consumed.consumedAt().isAfter(now);
    }

    private static boolean hasValidLegacyIntakeBounds(Draft consumed) {
        return consumed.intakeStart() >= 1 && consumed.sourceCutoff() >= consumed.intakeStart();
    }

    private Instant consumptionBoundary(Proof proof, Draft consumed) {
        Order order = orders.findBySellerIdAndId(proof.conversation().getSellerId(), consumed.orderId())
                .orElseThrow(() -> CheckoutModels.rejected("CHECKOUT_RECEIPT_INVALID"));
        if (!matchesConsumedOrder(proof, consumed, order)) {
            throw CheckoutModels.rejected("CHECKOUT_RECEIPT_INVALID");
        }
        Instant boundary = resolveConsumedTimestamp(proof, consumed, order);
        if (boundary.isBefore(order.getCreatedAt()) || boundary.isAfter(store.now().plusSeconds(5))) {
            throw newPurchaseRejected(proof, consumed, "INVALID_CONSUMPTION_BOUNDARY");
        }
        return boundary;
    }

    private static boolean matchesConsumedOrder(Proof proof, Draft consumed, Order order) {
        if (!proof.conversation().getId().equals(order.getConversationId()) || consumed.command() == null) {
            return false;
        }
        return consumed.command().idempotencyKey().equals(order.getIdempotencyKey());
    }

    private Instant resolveConsumedTimestamp(Proof proof, Draft consumed, Order order) {
        if (consumed.consumedAt() != null) {
            return consumed.consumedAt();
        }
        // Legacy drafts have no consumption timestamp. Only the sent reply bound to
        // that consumed approval can establish a later boundary; quote time cannot.
        Approval approval = consumed.approval();
        if (approval == null) {
            throw newPurchaseRejected(proof, consumed, "LEGACY_APPROVAL_UNAVAILABLE");
        }
        Timestamp sent = store.latestSentApprovalTimestamp(proof, approval, order.getCreatedAt());
        if (sent == null) {
            throw newPurchaseRejected(proof, consumed, "LEGACY_RECEIPT_UNAVAILABLE");
        }
        return sent.toInstant();
    }

    boolean samePreparedPurchase(PrepareRequest request, Draft draft, String phone) {
        OrderCommand command = draft.command();
        if (!matchesDeliveryAndItemCount(request, command, phone)) {
            return false;
        }
        if (!matchesPreparedItems(request.items(), command.items(), draft.catalogPrices())) {
            return false;
        }
        BigDecimal total = command.items().stream()
                .map(item -> item.agreedUnitPrice().multiply(BigDecimal.valueOf(item.quantity())))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return draft.summary().equals(CheckoutModels.summary(new SummarySpec(command, total, request.language())));
    }

    private static boolean matchesDeliveryAndItemCount(PrepareRequest request, OrderCommand command, String phone) {
        if (command == null || request.items().size() != command.items().size()) {
            return false;
        }
        return command.deliveryName().equals(request.deliveryName().trim())
                && command.deliveryPhone().equals(phone)
                && command.shippingCity().equals(request.shippingCity().trim())
                && command.shippingAddress().equals(request.shippingAddress().trim());
    }

    private static boolean matchesPreparedItems(
            List<OrderDTOs.OrderItemRequest> requested,
            List<OrderDTOs.OrderItemRequest> quotedItems,
            List<OrderItemPreparationService.CatalogPriceSnapshot> snapshots) {
        for (int index = 0; index < requested.size(); index++) {
            OrderDTOs.OrderItemRequest proposed = requested.get(index);
            OrderDTOs.OrderItemRequest quoted = quotedItems.get(index);
            if (!matchesPreparedItem(proposed, quoted, snapshots)) {
                return false;
            }
        }
        return true;
    }

    private static boolean matchesPreparedItem(
            OrderDTOs.OrderItemRequest proposed,
            OrderDTOs.OrderItemRequest quoted,
            List<OrderItemPreparationService.CatalogPriceSnapshot> snapshots) {
        if (proposed == null || !quoted.productId().equals(proposed.productId())) {
            return false;
        }
        if (!quoted.quantity().equals(proposed.quantity())) {
            return false;
        }
        BigDecimal price = resolveProposedPrice(proposed, quoted.productId(), snapshots);
        return price != null && price.compareTo(quoted.agreedUnitPrice()) == 0;
    }

    private static BigDecimal resolveProposedPrice(
            OrderDTOs.OrderItemRequest proposed,
            UUID productId,
            List<OrderItemPreparationService.CatalogPriceSnapshot> snapshots) {
        if (proposed.agreedUnitPrice() != null) {
            return proposed.agreedUnitPrice();
        }
        if (snapshots == null) {
            return null;
        }
        return snapshots.stream()
                .filter(snapshot -> productId.equals(snapshot.productId()))
                .map(OrderItemPreparationService.CatalogPriceSnapshot::catalogPrice)
                .findFirst()
                .orElse(null);
    }

    String validatedPhone(String raw, Proof proof) {
        requireValidPhoneFormat(raw);
        String phone = PhoneNumberUtils.normalize(raw);
        if (!PhoneNumberUtils.isValid(phone) || hasLowDigitVariety(raw, phone)) {
            throw CheckoutModels.rejected("INSTAGRAM_CHECKOUT_PHONE_REQUIRED");
        }
        if (matchesSenderOrMerchantIdentity(phone, proof)) {
            throw CheckoutModels.rejected("INSTAGRAM_CHECKOUT_PHONE_REQUIRED");
        }
        return phone;
    }

    private static void requireValidPhoneFormat(String raw) {
        if (!StringUtils.hasText(raw) || !PHONE_CHARS.matcher(raw).matches()) {
            throw CheckoutModels.rejected("INSTAGRAM_CHECKOUT_PHONE_REQUIRED");
        }
    }

    private static boolean hasLowDigitVariety(String raw, String phone) {
        if (raw.replaceAll("[^0-9]", "").chars().distinct().count() < 2) {
            return true;
        }
        return phone.startsWith("212") && phone.length() == 12 && phone.substring(3).chars().distinct().count() < 2;
    }

    private static boolean matchesSenderOrMerchantIdentity(String phone, Proof proof) {
        if (phone.equals(PhoneNumberUtils.normalize(proof.conversation().getProviderExternalId()))) {
            return true;
        }
        return phone.equals(PhoneNumberUtils.normalize(proof.accountId()));
    }

    long currentIntakeStart(Proof proof) {
        return proof.sources().stream()
                .filter(Source::semantic)
                .filter(source -> purchaseIntake(source.text()))
                .mapToLong(Source::id)
                .min()
                .orElse(0);
    }

    private static boolean purchaseIntake(String text) {
        String normalized = CheckoutModels.normalizeConfirmation(text);
        return CheckoutModels.NEW_PURCHASE.matcher(normalized).find()
                || PURCHASE_INTAKE.matcher(normalized).find()
                || DARIJA_DELIVERY_INTAKE.matcher(normalized).matches();
    }

    void verifyDeliveryPhoneProvenance(Proof proof, Draft prior, long intakeStart, String phone) {
        List<String> phoneTexts = store.currentPurchasePhoneTexts(
                proof.conversation().getSellerId(), proof.conversation().getId(), proof, intakeStart);
        if (!phoneProvidedByCustomer(phoneTexts, phone) && !previouslyVerifiedInstagramDeliveryPhone(proof, prior, phoneTexts, phone)) {
            throw CheckoutModels.rejected("CHECKOUT_PHONE_NOT_PROVIDED");
        }
    }

    private static boolean phoneProvidedByCustomer(List<String> texts, String phone) {
        for (String text : texts) {
            var candidate = PHONE_CANDIDATE.matcher(text);
            while (candidate.find()) {
                if (phone.equals(PhoneNumberUtils.normalize(candidate.group()))) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean previouslyVerifiedInstagramDeliveryPhone(Proof proof, Draft prior, List<String> texts, String phone) {
        if (!isPriorInstagramDraftReusable(proof, prior) || !textsPreserveVerifiedPhone(texts, phone)) {
            return false;
        }
        UUID previousCheckoutId = resolvePreviousCheckoutId(prior);
        if (previousCheckoutId == null) {
            return false;
        }
        return matchesPreviousConfirmedOrder(proof, prior, previousCheckoutId, phone);
    }

    private static boolean isPriorInstagramDraftReusable(Proof proof, Draft prior) {
        if (!proof.conversation().isInstagram() || prior == null) {
            return false;
        }
        if (prior.cancelledAt() != null || prior.checkoutId() == null) {
            return false;
        }
        if (prior.command() == null) {
            return false;
        }
        return proof.conversation().getIntegrationId().equals(prior.integrationId()) && prior.generation() == proof.generation();
    }

    private static boolean textsPreserveVerifiedPhone(List<String> texts, String phone) {
        for (String text : texts) {
            if (PHONE_REUSE_INVALIDATION.matcher(CheckoutModels.normalizeConfirmation(text)).find()) {
                return false;
            }
            if (containsConflictingPhone(text, phone)) {
                return false;
            }
        }
        return true;
    }

    private static boolean containsConflictingPhone(String text, String phone) {
        var candidate = PHONE_CANDIDATE.matcher(text);
        while (candidate.find()) {
            String supplied = PhoneNumberUtils.normalize(candidate.group());
            if (PhoneNumberUtils.isValid(supplied) && !phone.equals(supplied)) {
                return true;
            }
        }
        return false;
    }

    private static UUID resolvePreviousCheckoutId(Draft prior) {
        if (prior.orderId() != null) {
            return prior.checkoutId();
        }
        return CheckoutModels.validPurchaseEvidence(prior.purchaseEvidence())
                ? prior.purchaseEvidence().previousCheckoutId()
                : null;
    }

    private boolean matchesPreviousConfirmedOrder(Proof proof, Draft prior, UUID previousCheckoutId, String phone) {
        String key = "checkout:" + previousCheckoutId;
        Order previous = orders.findBySellerIdAndIdempotencyKey(proof.conversation().getSellerId(), key).orElse(null);
        if (!isConfirmedOrderMatchingConversation(previous, proof, key)) {
            return false;
        }
        if (prior.orderId() != null && !prior.orderId().equals(previous.getId())) {
            return false;
        }
        return phone.equals(PhoneNumberUtils.normalize(previous.getDeliveryPhone()));
    }

    private static boolean isConfirmedOrderMatchingConversation(Order previous, Proof proof, String key) {
        if (previous == null || previous.getStatus() != OrderStatus.CONFIRMED) {
            return false;
        }
        if (!key.equals(previous.getIdempotencyKey())) {
            return false;
        }
        return proof.conversation().getSellerId().equals(previous.getSellerId())
                && proof.conversation().getId().equals(previous.getConversationId());
    }

    ResponseStatusException newPurchaseRejected(Proof proof, Draft draft, String subreason) {
        log.info("event=INSTAGRAM_NEW_PURCHASE_REJECTED seller_id={} conversation_id={} request_id={} checkout_id={} channel=INSTAGRAM result=BUSINESS_REJECTION reason=CHECKOUT_NEW_PURCHASE_REQUIRED subreason={} source_count={} semantic_text_count={}",
                proof.conversation().getSellerId(), proof.conversation().getId(), proof.requestId(),
                draft == null ? null : draft.checkoutId(), subreason, proof.sources().size(),
                proof.sources().stream().filter(Source::semantic).count());
        return CheckoutModels.rejected("CHECKOUT_NEW_PURCHASE_REQUIRED");
    }
}
