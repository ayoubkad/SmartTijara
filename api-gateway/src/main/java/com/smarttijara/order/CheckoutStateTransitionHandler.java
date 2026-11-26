package com.smarttijara.order;

import com.smarttijara.order.CheckoutContextService.ContextRequest;
import com.smarttijara.order.CheckoutContextService.ContextResponse;
import com.smarttijara.order.CheckoutContextService.OrderCommand;
import com.smarttijara.order.CheckoutContextService.PrepareRequest;
import com.smarttijara.order.CheckoutContextService.ReviewRequest;
import com.smarttijara.order.CheckoutModels.Approval;
import com.smarttijara.order.CheckoutModels.Draft;
import com.smarttijara.order.CheckoutModels.Proof;
import com.smarttijara.order.CheckoutModels.PurchaseWindow;
import com.smarttijara.order.CheckoutModels.Source;
import com.smarttijara.order.CheckoutModels.StageEvent;
import com.smarttijara.order.CheckoutModels.SummarySpec;
import com.smarttijara.product.Product;
import com.smarttijara.product.ProductRepository;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** Executes Instagram checkout context evaluation, preparation, review, authorization, and consumption transitions. */
@Component
@RequiredArgsConstructor
class CheckoutStateTransitionHandler {
    private final CheckoutProofValidator validator;
    private final CheckoutPersistenceSupport store;
    private final ProductRepository products;
    private final OrderItemPreparationService itemPreparation;

    private record ProposalContext(
            boolean semanticPurchase,
            boolean initialSemanticPurchase,
            boolean repeatedPurchase,
            PurchaseWindow window) {}

    private record PreparedDelivery(String phone, long intakeStart) {}

    private record RecapEligibility(boolean eligible, Long recapId) {}

    ContextResponse evaluateContext(ContextRequest request) {
        Proof proof = validator.proof(request);
        Draft draft = store.draft(request.sellerId(), request.conversationId());
        if (draft != null && draft.orderId() != null) {
            return resolveConsumedSuccessorContext(request, proof, draft);
        }
        draft = maybeInitializeIntakeDraft(request, proof, draft);
        return evaluate(request, proof, draft);
    }

    private ContextResponse resolveConsumedSuccessorContext(ContextRequest request, Proof proof, Draft draft) {
        ContextResponse current = evaluate(request, proof, draft);
        if ("CONSUMED".equals(current.status())) {
            return current;
        }
        // A fresh turn cannot accidentally become a review of the completed order.
        // Keep A intact until a semantic new-purchase proposal validates this evidence.
        try {
            PurchaseWindow window = validator.purchaseWindow(proof, draft);
            return new ContextResponse("NONE", null, null, null, null, "CHECKOUT_NEW_PURCHASE_REQUIRED",
                    null, false, window.evidence(), window.recovered() ? "VERIFIED" : null);
        } catch (org.springframework.web.server.ResponseStatusException unavailable) {
            CheckoutModels.stage(new StageEvent("INSTAGRAM_CHECKOUT_SUCCESSOR_RECOVERY", request.sellerId(),
                    request.conversationId(), request.requestId(), draft.checkoutId(), "REQUIRED"));
            return ContextResponse.recoveryRequired(unavailable.getReason());
        }
    }

    private Draft maybeInitializeIntakeDraft(ContextRequest request, Proof proof, Draft draft) {
        // Only a current, persisted purchase act starts intake. Historic delivery data
        // does not become a new draft merely because a model emits prepare_checkout.
        long currentIntake = validator.currentIntakeStart(proof);
        if (!shouldStartNewIntakeDraft(request, proof, draft, currentIntake)) {
            return draft;
        }
        Draft initialized = new Draft(null, proof.conversation().getIntegrationId(), proof.generation(), null,
                currentIntake, proof.cutoff(), null, null, store.now(), null, null, null, null, List.of(), null, null, List.of());
        store.store(request.sellerId(), request.conversationId(), initialized);
        return initialized;
    }

    private boolean shouldStartNewIntakeDraft(ContextRequest request, Proof proof, Draft draft, long currentIntake) {
        if (currentIntake <= 0) {
            return false;
        }
        if (draft != null && validator.samePreparationSource(request, proof, draft)) {
            return false;
        }
        return draft == null || isDraftSupersededForIntake(proof, draft);
    }

    private boolean isDraftSupersededForIntake(Proof proof, Draft draft) {
        return proof.newPurchase()
                || draft.cancelledAt() != null
                || draft.generation() != proof.generation()
                || draft.createdAt().isBefore(store.now().minus(Duration.ofHours(24)));
    }

    ContextResponse prepare(PrepareRequest request) {
        Proof proof = validator.proof(request.contextRequest());
        Draft prior = store.draft(request.sellerId(), request.conversationId());
        ProposalContext proposal = resolveProposalContext(request, proof, prior);
        String phone = validateDeliveryFields(request, proof);
        long intakeStart = resolveIntakeStart(proof, prior, proposal);
        validator.verifyDeliveryPhoneProvenance(proof, prior, intakeStart, phone);
        validateRequestedItemCount(request);
        if (proposal.repeatedPurchase()) {
            return handleRepeatedPrepare(request, prior, phone);
        }
        return createAndPersistPreparedDraft(request, proof, proposal, new PreparedDelivery(phone, intakeStart));
    }

    private ProposalContext resolveProposalContext(PrepareRequest request, Proof proof, Draft prior) {
        boolean semanticPurchase = request.purchaseIntent() != null || request.purchaseEvidence() != null;
        boolean initialSemanticPurchase = isInitialSemanticPurchase(request, prior);
        if (!semanticPurchase && hasLegacyConsumedOrder(prior)) {
            throw validator.newPurchaseRejected(proof, prior, "LEGACY_SUCCESSOR_REQUIRES_SEMANTIC_PROPOSAL");
        }
        if (initialSemanticPurchase) {
            return resolveInitialSemanticProposal(request, proof, prior);
        }
        if (semanticPurchase) {
            return resolveExplicitSemanticProposal(request, proof, prior);
        }
        return resolveLegacyProposal(request, proof, prior);
    }

    private static boolean isInitialSemanticPurchase(PrepareRequest request, Draft prior) {
        if (request.purchaseIntent() == null || request.purchaseEvidence() != null) {
            return false;
        }
        return prior == null || (prior.orderId() == null && prior.purchaseEvidence() == null);
    }

    private boolean hasLegacyConsumedOrder(Draft prior) {
        return prior != null && prior.orderId() != null && validator.needsLegacyRecovery(prior);
    }

    private ProposalContext resolveInitialSemanticProposal(PrepareRequest request, Proof proof, Draft prior) {
        if (!request.purchaseIntent().newPurchase()) {
            throw CheckoutModels.rejected("CHECKOUT_PURCHASE_INTENT_REQUIRED");
        }
        boolean repeated = prior != null && validator.samePreparationSource(request.contextRequest(), proof, prior);
        return new ProposalContext(true, true, repeated, null);
    }

    private ProposalContext resolveExplicitSemanticProposal(PrepareRequest request, Proof proof, Draft prior) {
        if (!isValidSemanticProposalInput(request, prior)) {
            throw validator.newPurchaseRejected(proof, prior, "INVALID_PURCHASE_PROPOSAL");
        }
        if (prior.orderId() != null) {
            return resolveConsumedSemanticProposal(request, proof, prior);
        }
        boolean repeated = request.purchaseEvidence().equals(prior.purchaseEvidence())
                && validator.samePreparationSource(request.contextRequest(), proof, prior);
        if (!repeated) {
            throw validator.newPurchaseRejected(proof, prior, "PENDING_CHECKOUT_SOURCE_MISMATCH");
        }
        return new ProposalContext(true, false, true, null);
    }

    private ProposalContext resolveConsumedSemanticProposal(PrepareRequest request, Proof proof, Draft prior) {
        PurchaseWindow window = validator.purchaseWindow(proof, prior);
        if (!window.evidence().equals(request.purchaseEvidence())) {
            throw validator.newPurchaseRejected(proof, prior, "PURCHASE_EVIDENCE_MISMATCH");
        }
        return new ProposalContext(true, false, false, window);
    }

    private static boolean isValidSemanticProposalInput(PrepareRequest request, Draft prior) {
        if (prior == null || request.purchaseIntent() == null) {
            return false;
        }
        return request.purchaseIntent().newPurchase() && CheckoutModels.validPurchaseEvidence(request.purchaseEvidence());
    }

    private ProposalContext resolveLegacyProposal(PrepareRequest request, Proof proof, Draft prior) {
        if (prior != null && prior.orderId() != null) {
            if (!proof.newPurchase()) {
                throw validator.newPurchaseRejected(proof, prior, "NEW_PURCHASE_NOT_ESTABLISHED");
            }
            return new ProposalContext(false, false, false, validator.purchaseWindow(proof, prior));
        }
        boolean repeated = prior != null && prior.purchaseEvidence() != null
                && validator.samePreparationSource(request.contextRequest(), proof, prior);
        return new ProposalContext(false, false, repeated, null);
    }

    private String validateDeliveryFields(PrepareRequest request, Proof proof) {
        CheckoutModels.requireField(request.deliveryName(), "CHECKOUT_NAME_REQUIRED");
        CheckoutModels.requireField(request.shippingCity(), "CHECKOUT_CITY_REQUIRED");
        CheckoutModels.requireField(request.shippingAddress(), "CHECKOUT_ADDRESS_REQUIRED");
        return validator.validatedPhone(request.deliveryPhone(), proof);
    }

    private long resolveIntakeStart(Proof proof, Draft prior, ProposalContext proposal) {
        long intakeStart = computeIntakeStartCandidate(proof, prior, proposal);
        if (intakeStart < 1) {
            throw CheckoutModels.rejected("CHECKOUT_PURCHASE_INTENT_REQUIRED");
        }
        return intakeStart;
    }

    private long computeIntakeStartCandidate(Proof proof, Draft prior, ProposalContext proposal) {
        if (proposal.window() != null && proposal.semanticPurchase()) {
            return proposal.window().intakeStart();
        }
        if (proposal.repeatedPurchase() || validator.isReusableDraft(prior, proof)) {
            return prior.intakeStart();
        }
        if (proposal.initialSemanticPurchase()) {
            return proof.sources().stream().filter(Source::semantic).mapToLong(Source::id).min().orElse(0);
        }
        return validator.currentIntakeStart(proof);
    }

    private static void validateRequestedItemCount(PrepareRequest request) {
        if (request.items() == null || request.items().isEmpty()) {
            throw CheckoutModels.rejected("INVALID_PRODUCT");
        }
        if (request.items().size() > 20) {
            throw CheckoutModels.rejected("INVALID_PRODUCT");
        }
    }

    private ContextResponse handleRepeatedPrepare(PrepareRequest request, Draft prior, String phone) {
        if (!validator.samePreparedPurchase(request, prior, phone)) {
            throw CheckoutModels.rejected("CHECKOUT_REVIEW_CHANGED");
        }
        return CheckoutModels.awaitingConfirmation(prior, "CHECKOUT_CONFIRMATION_REQUIRED");
    }

    private ContextResponse createAndPersistPreparedDraft(
            PrepareRequest request, Proof proof, ProposalContext proposal, PreparedDelivery delivery) {
        OrderItemPreparationService.PreparedOrder prepared = prepareAndVerifyStock(request);
        List<OrderDTOs.OrderItemRequest> quoted = prepared.items().stream()
                .map(item -> new OrderDTOs.OrderItemRequest(item.productId(), item.productName(), item.quantity(), item.agreedUnitPrice()))
                .toList();
        UUID checkoutId = UUID.randomUUID();
        OrderCommand command = new OrderCommand(request.deliveryName().trim(), delivery.phone(), request.shippingCity().trim(),
                request.shippingAddress().trim(), List.copyOf(quoted), "checkout:" + checkoutId);
        String summary = buildValidatedSummary(command, prepared.total(), request.language());
        Draft draft = new Draft(checkoutId, proof.conversation().getIntegrationId(), proof.generation(), request.requestId(),
                delivery.intakeStart(), proof.cutoff(), summary, command, store.now(), null, null, prepared.catalogPrices(),
                null, List.of(), null, proposal.window() == null ? null : proposal.window().evidence(), List.of());
        store.store(request.sellerId(), request.conversationId(), draft);
        CheckoutModels.stage(new StageEvent("INSTAGRAM_CHECKOUT_PREPARED", request.sellerId(),
                request.conversationId(), request.requestId(), checkoutId, "AWAITING_CONFIRMATION"));
        return new ContextResponse("AWAITING_CONFIRMATION", checkoutId, command, summary, null,
                "CHECKOUT_CONFIRMATION_REQUIRED", request.requestId(), false, null, null);
    }

    private OrderItemPreparationService.PreparedOrder prepareAndVerifyStock(PrepareRequest request) {
        try {
            var prepared = itemPreparation.prepare(request.sellerId(), request.items(),
                    OrderItemPreparationService.CatalogRequirement.REQUIRE_PRODUCT_ID);
            itemPreparation.requireAvailable(prepared);
            return prepared;
        } catch (OrderItemPreparationService.InvalidItemException invalid) {
            throw CheckoutModels.rejected(invalid.code());
        } catch (InsufficientStockException unavailable) {
            throw CheckoutModels.rejected("OUT_OF_STOCK");
        }
    }

    private static String buildValidatedSummary(OrderCommand command, BigDecimal total, String language) {
        String summary = CheckoutModels.summary(new SummarySpec(command, total, language));
        if (summary.getBytes(StandardCharsets.UTF_8).length > 1000) {
            throw CheckoutModels.rejected("CHECKOUT_SUMMARY_TOO_LONG");
        }
        if (!summary.equals(com.smarttijara.common.CustomerMessageSanitizer.forCustomer(summary))) {
            throw CheckoutModels.rejected("CHECKOUT_SUMMARY_UNAVAILABLE");
        }
        return summary;
    }

    OrderDTOs.CreateOrderRequest authorize(OrderDTOs.CreateOrderRequest request) {
        ContextRequest context = buildAuthorizedContextRequest(request);
        Proof proof = validator.proof(context);
        Draft draft = store.draft(request.sellerId(), request.conversationId());
        if (draft == null || !request.checkoutId().equals(draft.checkoutId())) {
            throw CheckoutModels.rejected("CHECKOUT_NOT_READY");
        }
        ContextResponse eligibility = evaluate(context, proof, draft);
        verifyAuthorizedEligibility(eligibility);
        if (draft.orderId() == null) {
            verifyLockedCatalogPrices(request.sellerId(), draft);
        }
        OrderCommand command = draft.command();
        CheckoutModels.stage(new StageEvent("INSTAGRAM_CHECKOUT_READY", request.sellerId(),
                request.conversationId(), request.requestId(), draft.checkoutId(), eligibility.status()));
        return new OrderDTOs.CreateOrderRequest(request.sellerId(), request.conversationId(), command.idempotencyKey(),
                command.deliveryName(), command.deliveryPhone(), null, command.shippingCity(), command.shippingAddress(),
                null, null, null, null, command.items(), "AI", draft.checkoutId(), request.sourceMessageId(), request.requestId());
    }

    private static ContextRequest buildAuthorizedContextRequest(OrderDTOs.CreateOrderRequest request) {
        if (request.checkoutId() == null || request.sourceMessageId() == null) {
            throw CheckoutModels.rejected("CHECKOUT_NOT_READY");
        }
        if (request.requestId() == null) {
            throw CheckoutModels.rejected("CHECKOUT_NOT_READY");
        }
        return new ContextRequest(request.sellerId(), request.conversationId(), request.sourceMessageId(), request.requestId());
    }

    private static void verifyAuthorizedEligibility(ContextResponse eligibility) {
        if ("READY".equals(eligibility.status()) || "CONSUMED".equals(eligibility.status())) {
            return;
        }
        throw CheckoutModels.rejected(eligibility.reason() == null ? "CHECKOUT_NOT_READY" : eligibility.reason());
    }

    private void verifyLockedCatalogPrices(UUID sellerId, Draft draft) {
        List<OrderDTOs.OrderItemRequest> sortedItems = draft.command().items().stream()
                .sorted(Comparator.comparing(value -> value.productId().toString()))
                .toList();
        for (OrderDTOs.OrderItemRequest item : sortedItems) {
            verifySingleLockedItemPrice(sellerId, item, draft);
        }
    }

    private void verifySingleLockedItemPrice(UUID sellerId, OrderDTOs.OrderItemRequest item, Draft draft) {
        Product product = requireOwnedProduct(sellerId, item.productId());
        BigDecimal quotedCatalogPrice = quotedCatalogPriceForItem(item, draft);
        verifyExactCatalogPrice(product, quotedCatalogPrice);
    }

    private Product requireOwnedProduct(UUID sellerId, UUID productId) {
        Product product = products.findByIdForUpdate(productId)
                .orElseThrow(() -> CheckoutModels.rejected("INVALID_PRODUCT"));
        if (!sellerId.equals(product.getSellerId())) {
            throw CheckoutModels.rejected("INVALID_PRODUCT");
        }
        return product;
    }

    private static void verifyExactCatalogPrice(Product product, BigDecimal quotedCatalogPrice) {
        if (product.getPrice() == null || quotedCatalogPrice == null) {
            throw CheckoutModels.rejected("PRICE_CHANGED");
        }
        if (product.getPrice().compareTo(quotedCatalogPrice) != 0) {
            throw CheckoutModels.rejected("PRICE_CHANGED");
        }
    }

    private static BigDecimal quotedCatalogPriceForItem(OrderDTOs.OrderItemRequest item, Draft draft) {
        if (draft.catalogPrices() == null) {
            return item.agreedUnitPrice();
        }
        return draft.catalogPrices().stream()
                .filter(snapshot -> snapshot != null && item.productId().equals(snapshot.productId()))
                .map(OrderItemPreparationService.CatalogPriceSnapshot::catalogPrice)
                .findFirst()
                .orElseThrow(() -> CheckoutModels.rejected("CHECKOUT_NOT_READY"));
    }

    void consume(OrderDTOs.CreateOrderRequest request, OrderDTOs.OrderResponse response) {
        Draft draft = store.draft(request.sellerId(), request.conversationId());
        if (!isValidConsumptionReceipt(request, draft, response)) {
            throw CheckoutModels.rejected("CHECKOUT_RECEIPT_INVALID");
        }
        store.store(request.sellerId(), request.conversationId(), new Draft(draft.checkoutId(), draft.integrationId(), draft.generation(),
                draft.summaryRequestId(), draft.intakeStart(), draft.sourceCutoff(), draft.summary(), draft.command(), draft.createdAt(),
                response.id(), null, draft.catalogPrices(), draft.approval(), draft.approvedSourceIds(),
                draft.orderId() == null ? store.now() : draft.consumedAt(), draft.purchaseEvidence(), CheckoutModels.reviewedSources(draft)));
        CheckoutModels.stage(new StageEvent("INSTAGRAM_ORDER_RECEIPT", request.sellerId(),
                request.conversationId(), request.requestId(), draft.checkoutId(), response.status().name()));
    }

    private static boolean isValidConsumptionReceipt(
            OrderDTOs.CreateOrderRequest request, Draft draft, OrderDTOs.OrderResponse response) {
        if (!matchesReceiptIdentity(request, draft, response)) {
            return false;
        }
        if (draft.orderId() == null) {
            return response.status() == OrderStatus.CONFIRMED;
        }
        return draft.orderId().equals(response.id());
    }

    private static boolean matchesReceiptIdentity(
            OrderDTOs.CreateOrderRequest request, Draft draft, OrderDTOs.OrderResponse response) {
        if (draft == null || response.id() == null) {
            return false;
        }
        if (!request.checkoutId().equals(draft.checkoutId())) {
            return false;
        }
        return request.sellerId().equals(response.sellerId()) && request.conversationId().equals(response.conversationId());
    }

    ContextResponse review(ReviewRequest request) {
        if (request.decision() == null || !request.decision().consistent()) {
            throw CheckoutModels.rejected("CHECKOUT_CONFIRMATION_REQUIRED");
        }
        Proof proof = validator.proof(request.contextRequest());
        Draft draft = loadEligibleReviewDraft(request, proof);
        if (!"CONFIRM_ORDER".equals(request.decision().intent())) {
            return handleNonConfirmReview(request, proof, draft);
        }
        return confirmDraftReview(request, proof, draft);
    }

    private Draft loadEligibleReviewDraft(ReviewRequest request, Proof proof) {
        Draft draft = store.draft(request.sellerId(), request.conversationId());
        if (draft == null || !request.checkoutId().equals(draft.checkoutId())) {
            throw CheckoutModels.rejected("CHECKOUT_NOT_READY");
        }
        if (!request.summaryRequestId().equals(draft.summaryRequestId())) {
            throw CheckoutModels.rejected("CHECKOUT_NOT_READY");
        }
        ContextResponse current = evaluate(request.contextRequest(), proof, draft);
        if (!current.confirmationEligible()) {
            throw CheckoutModels.rejected(current.reason());
        }
        return draft;
    }

    private ContextResponse handleNonConfirmReview(ReviewRequest request, Proof proof, Draft draft) {
        if (draft.orderId() != null) {
            return ContextResponse.none("CHECKOUT_NEW_PURCHASE_REQUIRED");
        }
        String intent = request.decision().intent();
        if ("REJECT_ORDER".equals(intent)) {
            return rejectDraft(request, draft, intent);
        }
        if (Boolean.TRUE.equals(request.decision().requestedChanges())) {
            return expireDraftForChanges(request, proof, draft, intent);
        }
        return deferUnclearReview(request, proof, draft, intent);
    }

    private ContextResponse rejectDraft(ReviewRequest request, Draft draft, String intent) {
        store.store(request.sellerId(), request.conversationId(), new Draft(draft.checkoutId(), draft.integrationId(), draft.generation(),
                draft.summaryRequestId(), draft.intakeStart(), draft.sourceCutoff(), draft.summary(), draft.command(),
                draft.createdAt(), null, store.now(), draft.catalogPrices(), null, List.of(), draft.consumedAt(), draft.purchaseEvidence(), List.of()));
        CheckoutModels.stage(new StageEvent("CHECKOUT_REVIEW_REFUSED", request.sellerId(),
                request.conversationId(), request.requestId(), draft.checkoutId(), intent));
        return ContextResponse.none("CHECKOUT_CANCELLED");
    }

    private ContextResponse expireDraftForChanges(ReviewRequest request, Proof proof, Draft draft, String intent) {
        store.store(request.sellerId(), request.conversationId(), new Draft(null, draft.integrationId(), draft.generation(), null,
                draft.intakeStart(), proof.cutoff(), null, null, draft.createdAt(), null, null, null, null, List.of(),
                draft.consumedAt(), draft.purchaseEvidence(), List.of()));
        CheckoutModels.stage(new StageEvent("CHECKOUT_REVIEW_REFUSED", request.sellerId(),
                request.conversationId(), request.requestId(), draft.checkoutId(), intent));
        return ContextResponse.none("CHECKOUT_NOT_READY");
    }

    private ContextResponse deferUnclearReview(ReviewRequest request, Proof proof, Draft draft, String intent) {
        List<Long> proofIds = CheckoutModels.sourceIds(proof);
        List<Long> retained = CheckoutModels.approvedSources(draft).stream().filter(id -> !proofIds.contains(id)).toList();
        List<Long> reviewed = mergeDistinctIds(CheckoutModels.reviewedSources(draft), proofIds);
        store.store(request.sellerId(), request.conversationId(), new Draft(draft.checkoutId(), draft.integrationId(), draft.generation(),
                draft.summaryRequestId(), draft.intakeStart(), draft.sourceCutoff(), draft.summary(), draft.command(), draft.createdAt(),
                null, null, draft.catalogPrices(), null, retained, draft.consumedAt(), draft.purchaseEvidence(), reviewed));
        CheckoutModels.stage(new StageEvent("CHECKOUT_REVIEW_REFUSED", request.sellerId(),
                request.conversationId(), request.requestId(), draft.checkoutId(), intent));
        return CheckoutModels.awaitingConfirmation(draft, "CHECKOUT_CONFIRMATION_REQUIRED");
    }

    private ContextResponse confirmDraftReview(ReviewRequest request, Proof proof, Draft draft) {
        List<Long> proofIds = CheckoutModels.sourceIds(proof);
        List<Long> covered = mergeDistinctIds(CheckoutModels.approvedSources(draft), proofIds);
        Approval approval = new Approval(draft.checkoutId(), draft.summaryRequestId(), store.sentRecapId(request.contextRequest(), draft),
                request.requestId(), request.sourceMessageId(), proofIds, proof.conversation().getIntegrationId(), proof.generation());
        Draft approved = new Draft(draft.checkoutId(), draft.integrationId(), draft.generation(), draft.summaryRequestId(),
                draft.intakeStart(), draft.sourceCutoff(), draft.summary(), draft.command(), draft.createdAt(), draft.orderId(),
                draft.cancelledAt(), draft.catalogPrices(), approval, covered, draft.consumedAt(), draft.purchaseEvidence(),
                CheckoutModels.reviewedSources(draft));
        store.store(request.sellerId(), request.conversationId(), approved);
        CheckoutModels.stage(new StageEvent("CHECKOUT_REVIEW_AUTHORIZED", request.sellerId(),
                request.conversationId(), request.requestId(), draft.checkoutId(), request.decision().intent()));
        return evaluate(request.contextRequest(), proof, approved);
    }

    private static List<Long> mergeDistinctIds(List<Long> existing, List<Long> additions) {
        List<Long> merged = new ArrayList<>(existing);
        additions.forEach(id -> {
            if (!merged.contains(id)) {
                merged.add(id);
            }
        });
        if (merged.size() > CheckoutModels.MAX_PURCHASE_SOURCES) {
            throw CheckoutModels.rejected("CHECKOUT_REVIEW_CHANGED");
        }
        return List.copyOf(merged);
    }

    private ContextResponse evaluate(ContextRequest request, Proof proof, Draft draft) {
        ContextResponse inactive = validateDraftActive(proof, draft);
        if (inactive != null) {
            return inactive;
        }
        Long recapId = store.sentRecapId(request, draft);
        boolean eligible = isEligibleForRecapReview(proof, draft, recapId);
        if (eligible && hasUnreviewedChangesSinceRecap(request, proof, draft, recapId)) {
            return CheckoutModels.awaitingConfirmation(draft, "CHECKOUT_REVIEW_CHANGED");
        }
        return buildBoundOrAwaitingResponse(request, proof, draft, new RecapEligibility(eligible, recapId));
    }

    private ContextResponse buildBoundOrAwaitingResponse(
            ContextRequest request, Proof proof, Draft draft, RecapEligibility recap) {
        boolean bound = recap.eligible() && validator.matchesApproval(request, proof, draft, recap.recapId());
        if (bound && draft.orderId() != null) {
            return buildConsumedOrderResponse(request, draft);
        }
        return new ContextResponse(bound ? "READY" : "AWAITING_CONFIRMATION", draft.checkoutId(), draft.command(),
                draft.summary(), null, bound ? "CHECKOUT_READY" : "CHECKOUT_CONFIRMATION_REQUIRED",
                draft.summaryRequestId(), recap.eligible(), null, null);
    }

    private ContextResponse validateDraftActive(Proof proof, Draft draft) {
        if (draft == null) {
            return ContextResponse.none("CHECKOUT_NOT_READY");
        }
        if (draft.cancelledAt() != null) {
            return ContextResponse.none("CHECKOUT_CANCELLED");
        }
        if (draft.checkoutId() == null) {
            return ContextResponse.none("CHECKOUT_NOT_READY");
        }
        if (!matchesActiveConnection(proof, draft)) {
            return ContextResponse.none("CHECKOUT_CONNECTION_CHANGED");
        }
        if (draft.createdAt().isBefore(store.now().minus(Duration.ofHours(24)))) {
            return ContextResponse.none("CHECKOUT_EXPIRED");
        }
        return null;
    }

    private static boolean matchesActiveConnection(Proof proof, Draft draft) {
        return draft.integrationId().equals(proof.conversation().getIntegrationId()) && draft.generation() == proof.generation();
    }

    private static boolean isEligibleForRecapReview(Proof proof, Draft draft, Long recapId) {
        if (recapId == null) {
            return false;
        }
        List<Long> reviewed = CheckoutModels.reviewedSources(draft);
        return proof.sources().stream().allMatch(source ->
                source.semantic() && source.id() > draft.sourceCutoff() && !reviewed.contains(source.id()));
    }

    private boolean hasUnreviewedChangesSinceRecap(ContextRequest request, Proof proof, Draft draft, long recapId) {
        if (!validator.freshAfterReviewedSources(request, proof, draft)) {
            return true;
        }
        List<Long> intervening = store.interveningCustomerMessageIds(
                request.sellerId(), request.conversationId(), recapId, proof.sources().get(0).id());
        List<Long> approved = CheckoutModels.approvedSources(draft);
        List<Long> reviewed = CheckoutModels.reviewedSources(draft);
        return intervening.stream().anyMatch(id -> !approved.contains(id) && !reviewed.contains(id));
    }

    private ContextResponse buildConsumedOrderResponse(ContextRequest request, Draft draft) {
        Order order = validator.findOrder(request.sellerId(), draft.orderId()).orElse(null);
        if (order == null || !request.conversationId().equals(order.getConversationId())) {
            return ContextResponse.none("CHECKOUT_RECEIPT_INVALID");
        }
        return new ContextResponse("CONSUMED", draft.checkoutId(), draft.command(), null,
                OrderDTOs.OrderResponse.fromEntity(order, true), "ALREADY_CONFIRMED",
                draft.summaryRequestId(), true, null, null);
    }
}
