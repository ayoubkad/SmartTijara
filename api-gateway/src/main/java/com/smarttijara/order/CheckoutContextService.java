package com.smarttijara.order;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/** Shared conversational quote/confirmation boundary; final stock and order logic stays in OrderService. */
@Service
@RequiredArgsConstructor
public class CheckoutContextService {
    private final CheckoutStateTransitionHandler transitions;

    public record ContextRequest(@NotNull UUID sellerId, @NotNull UUID conversationId,
            @NotBlank @Size(max = 512) String sourceMessageId, @NotNull UUID requestId) {}

    public record PrepareRequest(@NotNull UUID sellerId, @NotNull UUID conversationId,
            @NotBlank @Size(max = 512) String sourceMessageId, @NotNull UUID requestId,
            @Size(max = 150) String deliveryName, @Size(max = 30) String deliveryPhone,
            @Size(max = 100) String shippingCity, @Size(max = 1000) String shippingAddress,
            @Valid List<OrderDTOs.OrderItemRequest> items, @Size(max = 2) String language,
            @Valid @JsonInclude(JsonInclude.Include.NON_NULL)
            @JsonDeserialize(using = CheckoutJsonCodecs.PurchaseIntentWireDeserializer.class) PurchaseIntent purchaseIntent,
            @Valid @JsonInclude(JsonInclude.Include.NON_NULL)
            @JsonDeserialize(using = CheckoutJsonCodecs.PurchaseEvidenceWireDeserializer.class) PurchaseEvidence purchaseEvidence) {
        public PrepareRequest(UUID sellerId, UUID conversationId, String sourceMessageId, UUID requestId,
                String deliveryName, String deliveryPhone, String shippingCity, String shippingAddress,
                List<OrderDTOs.OrderItemRequest> items, String language) {
            this(sellerId, conversationId, sourceMessageId, requestId, deliveryName, deliveryPhone, shippingCity,
                    shippingAddress, items, language, null, null);
        }

        ContextRequest contextRequest() {
            return new ContextRequest(sellerId, conversationId, sourceMessageId, requestId);
        }
    }

    @JsonDeserialize(using = CheckoutJsonCodecs.PurchaseIntentDeserializer.class)
    public record PurchaseIntent(@NotNull String intent, @NotNull Boolean ambiguous) {
        boolean newPurchase() {
            return "NEW_PURCHASE_INTENT".equals(intent) && Boolean.FALSE.equals(ambiguous);
        }
    }

    @JsonDeserialize(using = CheckoutJsonCodecs.PurchaseEvidenceDeserializer.class)
    public record PurchaseEvidence(@NotNull UUID previousCheckoutId,
            @NotNull @Size(min = 1, max = CheckoutModels.MAX_PURCHASE_SOURCES) List<@NotBlank @Size(max = 512) String> sourceMessageIds) {}

    public record OrderCommand(String deliveryName, String deliveryPhone, String shippingCity, String shippingAddress,
            List<OrderDTOs.OrderItemRequest> items, String idempotencyKey) {
        @Override
        public String toString() {
            return "OrderCommand[idempotencyKey=" + idempotencyKey + "]";
        }
    }

    public record ContextResponse(String status, UUID checkoutId, OrderCommand orderCommand,
            String summary, OrderDTOs.OrderResponse receipt, String reason,
            UUID summaryRequestId, boolean confirmationEligible,
            @JsonInclude(JsonInclude.Include.NON_NULL) PurchaseEvidence purchaseEvidence,
            @JsonInclude(JsonInclude.Include.NON_NULL) String successorRecovery) {
        public static ContextResponse none(String reason) {
            return new ContextResponse("NONE", null, null, null, null, reason, null, false, null, null);
        }

        public static ContextResponse recoveryRequired(String reason) {
            return new ContextResponse("NONE", null, null, null, null, reason, null, false, null, "REQUIRED");
        }

        @Override
        public String toString() {
            return "CheckoutContext[status=" + status + ",checkoutId=" + checkoutId + "]";
        }
    }

    @JsonDeserialize(using = CheckoutJsonCodecs.DecisionDeserializer.class)
    public record Decision(@NotNull String intent, @NotNull @JsonProperty("explicit_approval") Boolean explicitApproval,
            @NotNull @JsonProperty("requested_changes") Boolean requestedChanges,
            @NotNull Boolean ambiguous) {
        boolean consistent() {
            if (hasMissingFlags()) {
                return false;
            }
            return matchesIntentFlags();
        }

        private boolean hasMissingFlags() {
            return intent == null || explicitApproval == null || requestedChanges == null || ambiguous == null;
        }

        private boolean matchesIntentFlags() {
            return switch (intent) {
                case "CONFIRM_ORDER" -> isConfirmDecision();
                case "MODIFY_ORDER" -> isModifyDecision();
                case "REJECT_ORDER" -> isRejectDecision();
                case "UNCLEAR" -> isUnclearDecision();
                default -> false;
            };
        }

        private boolean isConfirmDecision() {
            return explicitApproval && !requestedChanges && !ambiguous;
        }

        private boolean isModifyDecision() {
            return !explicitApproval && requestedChanges && !ambiguous;
        }

        private boolean isRejectDecision() {
            return !explicitApproval && !requestedChanges && !ambiguous;
        }

        private boolean isUnclearDecision() {
            return !explicitApproval && ambiguous;
        }
    }

    public record ReviewRequest(@NotNull UUID sellerId, @NotNull UUID conversationId,
            @NotBlank @Size(max = 512) String sourceMessageId, @NotNull UUID requestId,
            @NotNull UUID checkoutId, @NotNull UUID summaryRequestId, @NotNull @Valid Decision decision) {
        ContextRequest contextRequest() {
            return new ContextRequest(sellerId, conversationId, sourceMessageId, requestId);
        }
    }

    /** Called after the existing durable claim, inside its conversation lock/transaction. */
    @Transactional
    public ContextResponse context(ContextRequest request) {
        try {
            return transitions.evaluateContext(request);
        } catch (ResponseStatusException unavailable) {
            // Checkout readiness must not make an otherwise valid conversational claim fail.
            return ContextResponse.none(unavailable.getReason());
        }
    }

    @Transactional
    public ContextResponse prepare(PrepareRequest request) {
        return transitions.prepare(request);
    }

    /** Authorizes and returns only stored command data inside the OrderService transaction. */
    @Transactional
    public OrderDTOs.CreateOrderRequest authorize(OrderDTOs.CreateOrderRequest request) {
        return transitions.authorize(request);
    }

    @Transactional
    public void consume(OrderDTOs.CreateOrderRequest request, OrderDTOs.OrderResponse response) {
        transitions.consume(request, response);
    }

    /** Nonmutating model proposal is bound to current DB evidence under the same conversation lock. */
    @Transactional
    public ContextResponse review(ReviewRequest request) {
        return transitions.review(request);
    }

    static String normalizeConfirmation(String value) {
        return CheckoutModels.normalizeConfirmation(value);
    }
}
