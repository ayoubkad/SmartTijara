package com.smarttijara.order;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import com.smarttijara.auth.PhoneNumberUtils;
import com.smarttijara.conversation.Conversation;
import com.smarttijara.conversation.ConversationRepository;
import com.smarttijara.conversation.MessageClassifier;
import com.smarttijara.common.CustomerMessageSanitizer;
import com.smarttijara.instagram.InstagramSourceMetadata;
import com.smarttijara.product.Product;
import com.smarttijara.product.ProductRepository;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

/** Shared conversational quote/confirmation boundary; final stock and order logic stays in OrderService. */
@Service
@RequiredArgsConstructor
@Slf4j
public class CheckoutContextService {
    private final JdbcTemplate jdbc;
    private final ConversationRepository conversations;
    private final ProductRepository products;
    private final OrderRepository orders;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final OrderItemPreparationService itemPreparation;

    private static final Pattern PHONE_CHARS = Pattern.compile("^[+0-9\\s().-]+$");
    private static final Pattern PHONE_CANDIDATE = Pattern.compile("(?<![\\p{L}0-9])[+]?[0-9][0-9\\h().-]{7,24}[0-9](?![\\p{L}0-9])");
    private static final String PHONE_REFERENCE = "(?:\\b(?:phone(?: number)?|telephone|numero|number)\\b|رقم(?:ي|ك)?|هاتف(?:ي|ك)?|نمرتي|نمرة|نميرو)";
    private static final String PHONE_QUALIFIERS = "(?:(?:my|the|this|that|old|delivery|contact|mon|ma|le|la|ce|cet|ancien|ancienne|de|du|livraison|l)\\s+){0,5}";
    private static final String PHONE_INVALIDATION = "(?:(?<!sans )(?<!without )(?<!not )(?<!don t )(?<!pas )(?<!بلا ما )(?<!لا )"
            + "(?:\\b(?:chang\\p{L}*|replac\\p{L}*|remplac\\p{L}*)\\b|(?<![\\p{L}\\p{N}])(?:بدل|تبدل|غير)(?![\\p{L}\\p{N}]))"
            + "|do not use|don t use|n utilise plus|n utilise pas|n utilisez plus|n utilisez pas|ne plus utiliser|ne pas utiliser|ما تستعملش)";
    private static final Pattern PHONE_REUSE_INVALIDATION = Pattern.compile(PHONE_INVALIDATION + "\\s+" + PHONE_QUALIFIERS + PHONE_REFERENCE
            + "|" + PHONE_REFERENCE + "\\s+(?:(?:is|has|been|was|a|ete|est|devenu|هو|ولا)\\s+){0,4}"
            + "(?:changed|replaced|incorrect|invalid|wrong|change|remplace|invalide|تبدل|تغير|خطا|غلط|ما بقاتش)"
            + "|\\b(?:new|nouveau|nouvel)\\s+(?:phone number|number|numero)\\b|رقم\\s+(?:جديد|جديدة|اخر|اخرى)");
    private static final Pattern NEW_PURCHASE = Pattern.compile(
            "(?:\\b(?:new|another|separate|independent)\\s+order\\b|\\b(?:nouvelle|autre)\\s+commande\\b|"
                    + "\\bcommande\\s+(?:nouvelle|separee|independante|jdida)\\b|طلب(?:ية)?\\s+(?:جديد(?:ة)?|اخر|اخري|مستقل(?:ة)?))");
    private static final Pattern PURCHASE_INTAKE = Pattern.compile(
            "(?:\\b(?:bghit|baghi|bagha|nchri|sifto|sifet|acheter|commander|purchase|buy)\\b|"
                    + "\\b(?:je\\s+(?:veux|voudrais|prends|commande|souhaite)|i\\s+(?:want|would\\s+like))\\b|"
                    + "بغيت|باغي|باغية|بغينا|نشري|سيفط|صيفط|اريد|غادي ناخد)");
    private static final Pattern DARIJA_DELIVERY_INTAKE = Pattern.compile(
            "^(?:صفي|صافي)\\s+عجبني\\s+(?:هاد|هذا)\\s+(?:(?!(?:ما|لا|ماشي)\\s)[\\p{L}\\p{N}]+\\s+){1,12}صفطو\\s+ليا$");
    private static final int MAX_PURCHASE_SOURCES = 200;

    public record ContextRequest(@NotNull UUID sellerId, @NotNull UUID conversationId,
            @NotBlank @Size(max = 512) String sourceMessageId, @NotNull UUID requestId) {}
    public record PrepareRequest(@NotNull UUID sellerId, @NotNull UUID conversationId,
            @NotBlank @Size(max = 512) String sourceMessageId, @NotNull UUID requestId,
            @Size(max = 150) String deliveryName, @Size(max = 30) String deliveryPhone,
            @Size(max = 100) String shippingCity, @Size(max = 1000) String shippingAddress,
            @Valid List<OrderDTOs.OrderItemRequest> items, @Size(max = 2) String language,
            @Valid @JsonInclude(JsonInclude.Include.NON_NULL) @JsonDeserialize(using = PurchaseIntentWireDeserializer.class) PurchaseIntent purchaseIntent,
            @Valid @JsonInclude(JsonInclude.Include.NON_NULL) @JsonDeserialize(using = PurchaseEvidenceWireDeserializer.class) PurchaseEvidence purchaseEvidence) {
        public PrepareRequest(UUID sellerId, UUID conversationId, String sourceMessageId, UUID requestId,
                String deliveryName, String deliveryPhone, String shippingCity, String shippingAddress,
                List<OrderDTOs.OrderItemRequest> items, String language) {
            this(sellerId, conversationId, sourceMessageId, requestId, deliveryName, deliveryPhone, shippingCity,
                    shippingAddress, items, language, null, null);
        }
        ContextRequest contextRequest() { return new ContextRequest(sellerId, conversationId, sourceMessageId, requestId); }
    }
    @JsonDeserialize(using = PurchaseIntentDeserializer.class)
    public record PurchaseIntent(@NotNull String intent, @NotNull Boolean ambiguous) {
        boolean newPurchase() { return "NEW_PURCHASE_INTENT".equals(intent) && Boolean.FALSE.equals(ambiguous); }
    }
    /** Model semantics are separate from the application-owned source references. */
    public static class PurchaseIntentDeserializer extends JsonDeserializer<PurchaseIntent> {
        @Override public PurchaseIntent deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            Map<String, Object> values = new HashMap<>();
            if (parser.currentToken() != JsonToken.START_OBJECT) throw invalid(parser);
            while (parser.nextToken() != JsonToken.END_OBJECT) {
                if (parser.currentToken() != JsonToken.FIELD_NAME) throw invalid(parser);
                String key = parser.currentName();
                if (!Set.of("intent", "ambiguous").contains(key) || values.containsKey(key)) throw invalid(parser);
                JsonToken token = parser.nextToken();
                if ("intent".equals(key)) {
                    if (token != JsonToken.VALUE_STRING || !Set.of("NEW_PURCHASE_INTENT", "FOLLOW_UP", "UNCLEAR")
                            .contains(parser.getText())) throw invalid(parser);
                    values.put(key, parser.getText());
                } else {
                    if (token != JsonToken.VALUE_TRUE && token != JsonToken.VALUE_FALSE) throw invalid(parser);
                    values.put(key, token == JsonToken.VALUE_TRUE);
                }
            }
            if (!values.keySet().equals(Set.of("intent", "ambiguous"))) throw invalid(parser);
            return new PurchaseIntent((String) values.get("intent"), (Boolean) values.get("ambiguous"));
        }
        private static JsonMappingException invalid(JsonParser parser) {
            return JsonMappingException.from(parser, "Invalid purchase intent.");
        }
    }
    /** Reject explicit wire nulls while preserving omitted legacy creator properties. */
    public static class PurchaseIntentWireDeserializer extends PurchaseIntentDeserializer {
        @Override public PurchaseIntent getNullValue(DeserializationContext context) throws JsonMappingException {
            throw JsonMappingException.from(context.getParser(), "Invalid purchase intent.");
        }
        @Override public PurchaseIntent getAbsentValue(DeserializationContext context) { return null; }
    }
    @JsonDeserialize(using = PurchaseEvidenceDeserializer.class)
    public record PurchaseEvidence(@NotNull UUID previousCheckoutId,
            @NotNull @Size(min = 1, max = MAX_PURCHASE_SOURCES) List<@NotBlank @Size(max = 512) String> sourceMessageIds) {}
    public static class PurchaseEvidenceDeserializer extends JsonDeserializer<PurchaseEvidence> {
        @Override public PurchaseEvidence deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            Set<String> seen = new java.util.HashSet<>();
            UUID previous = null;
            List<String> sources = new ArrayList<>();
            if (parser.currentToken() != JsonToken.START_OBJECT) throw invalid(parser);
            while (parser.nextToken() != JsonToken.END_OBJECT) {
                if (parser.currentToken() != JsonToken.FIELD_NAME) throw invalid(parser);
                String key = parser.currentName();
                if (!Set.of("previousCheckoutId", "sourceMessageIds").contains(key) || !seen.add(key)) throw invalid(parser);
                JsonToken token = parser.nextToken();
                if ("previousCheckoutId".equals(key)) {
                    if (token != JsonToken.VALUE_STRING) throw invalid(parser);
                    try {
                        previous = UUID.fromString(parser.getText());
                        if (!previous.toString().equals(parser.getText())) throw invalid(parser);
                    } catch (IllegalArgumentException malformed) { throw invalid(parser); }
                } else {
                    if (token != JsonToken.START_ARRAY) throw invalid(parser);
                    while (parser.nextToken() != JsonToken.END_ARRAY) {
                        if (parser.currentToken() != JsonToken.VALUE_STRING || sources.size() >= MAX_PURCHASE_SOURCES) throw invalid(parser);
                        sources.add(parser.getText());
                    }
                }
            }
            PurchaseEvidence evidence = new PurchaseEvidence(previous, List.copyOf(sources));
            if (!seen.equals(Set.of("previousCheckoutId", "sourceMessageIds")) || !validPurchaseEvidence(evidence)) throw invalid(parser);
            return evidence;
        }
        private static JsonMappingException invalid(JsonParser parser) {
            return JsonMappingException.from(parser, "Invalid purchase evidence.");
        }
    }
    public static class PurchaseEvidenceWireDeserializer extends PurchaseEvidenceDeserializer {
        @Override public PurchaseEvidence getNullValue(DeserializationContext context) throws JsonMappingException {
            throw JsonMappingException.from(context.getParser(), "Invalid purchase evidence.");
        }
        @Override public PurchaseEvidence getAbsentValue(DeserializationContext context) { return null; }
    }
    public record OrderCommand(String deliveryName, String deliveryPhone, String shippingCity, String shippingAddress,
            List<OrderDTOs.OrderItemRequest> items, String idempotencyKey) {
        @Override public String toString() { return "OrderCommand[idempotencyKey=" + idempotencyKey + "]"; }
    }
    public record ContextResponse(String status, UUID checkoutId, OrderCommand orderCommand,
            String summary, OrderDTOs.OrderResponse receipt, String reason,
            UUID summaryRequestId, boolean confirmationEligible,
            @JsonInclude(JsonInclude.Include.NON_NULL) PurchaseEvidence purchaseEvidence,
            @JsonInclude(JsonInclude.Include.NON_NULL) String successorRecovery) {
        public ContextResponse(String status, UUID checkoutId, OrderCommand orderCommand, String summary,
                OrderDTOs.OrderResponse receipt, String reason, UUID summaryRequestId, boolean confirmationEligible,
                PurchaseEvidence purchaseEvidence) {
            this(status, checkoutId, orderCommand, summary, receipt, reason, summaryRequestId, confirmationEligible, purchaseEvidence, null);
        }
        public ContextResponse(String status, UUID checkoutId, OrderCommand orderCommand, String summary,
                OrderDTOs.OrderResponse receipt, String reason, UUID summaryRequestId, boolean confirmationEligible) {
            this(status, checkoutId, orderCommand, summary, receipt, reason, summaryRequestId, confirmationEligible, null);
        }
        public ContextResponse(String status, UUID checkoutId, OrderCommand orderCommand,
                String summary, OrderDTOs.OrderResponse receipt, String reason) {
            this(status, checkoutId, orderCommand, summary, receipt, reason, null, false);
        }
        public static ContextResponse none(String reason) { return new ContextResponse("NONE", null, null, null, null, reason); }
        public static ContextResponse recoveryRequired(String reason) {
            return new ContextResponse("NONE", null, null, null, null, reason, null, false, null, "REQUIRED");
        }
        @Override public String toString() { return "CheckoutContext[status=" + status + ",checkoutId=" + checkoutId + "]"; }
    }
    @JsonDeserialize(using = DecisionDeserializer.class)
    public record Decision(@NotNull String intent, @NotNull @JsonProperty("explicit_approval") Boolean explicitApproval,
            @NotNull @JsonProperty("requested_changes") Boolean requestedChanges,
            @NotNull Boolean ambiguous) {
        boolean consistent() {
            if (intent == null || explicitApproval == null || requestedChanges == null || ambiguous == null) return false;
            return switch (intent) {
                case "CONFIRM_ORDER" -> explicitApproval && !requestedChanges && !ambiguous;
                case "MODIFY_ORDER" -> !explicitApproval && requestedChanges && !ambiguous;
                case "REJECT_ORDER" -> !explicitApproval && !requestedChanges && !ambiguous;
                case "UNCLEAR" -> !explicitApproval && ambiguous;
                default -> false;
            };
        }
    }
    /** Strict local wire parser: no coercion, duplicate keys, extra IDs or private error values. */
    public static class DecisionDeserializer extends JsonDeserializer<Decision> {
        @Override public Decision deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            Set<String> keys = Set.of("intent", "explicit_approval", "requested_changes", "ambiguous");
            Map<String, Object> values = new HashMap<>();
            if (parser.currentToken() != JsonToken.START_OBJECT) throw invalid(parser);
            while (parser.nextToken() != JsonToken.END_OBJECT) {
                if (parser.currentToken() != JsonToken.FIELD_NAME) throw invalid(parser);
                String key = parser.currentName();
                if (!keys.contains(key) || values.containsKey(key)) throw invalid(parser);
                JsonToken token = parser.nextToken();
                if ("intent".equals(key)) {
                    if (token != JsonToken.VALUE_STRING || !Set.of("CONFIRM_ORDER", "MODIFY_ORDER", "REJECT_ORDER", "UNCLEAR")
                            .contains(parser.getText())) throw invalid(parser);
                    values.put(key, parser.getText());
                } else {
                    if (token != JsonToken.VALUE_TRUE && token != JsonToken.VALUE_FALSE) throw invalid(parser);
                    values.put(key, token == JsonToken.VALUE_TRUE);
                }
            }
            if (!values.keySet().equals(keys)) throw invalid(parser);
            return new Decision((String) values.get("intent"), (Boolean) values.get("explicit_approval"),
                    (Boolean) values.get("requested_changes"), (Boolean) values.get("ambiguous"));
        }
        private static JsonMappingException invalid(JsonParser parser) {
            return JsonMappingException.from(parser, "Invalid checkout decision.");
        }
    }
    public record ReviewRequest(@NotNull UUID sellerId, @NotNull UUID conversationId,
            @NotBlank @Size(max = 512) String sourceMessageId, @NotNull UUID requestId,
            @NotNull UUID checkoutId, @NotNull UUID summaryRequestId, @NotNull @Valid Decision decision) {
        ContextRequest contextRequest() { return new ContextRequest(sellerId, conversationId, sourceMessageId, requestId); }
    }
    private record Approval(UUID checkoutId, UUID summaryRequestId, long recapId, UUID requestId,
            String sourceMessageId, List<Long> sourceIds, UUID integrationId, long generation) {}
    private record Draft(UUID checkoutId, UUID integrationId, long generation, UUID summaryRequestId,
            long intakeStart, long sourceCutoff, String summary, OrderCommand command, Instant createdAt, UUID orderId,
            Instant cancelledAt, List<OrderItemPreparationService.CatalogPriceSnapshot> catalogPrices,
            Approval approval, List<Long> approvedSourceIds, Instant consumedAt, PurchaseEvidence purchaseEvidence,
            List<Long> reviewedSourceIds) {
        @Override public String toString() { return "CheckoutDraft[id=" + checkoutId + "]"; }
    }
    private record Source(long id, String text, boolean semantic, Instant occurredAt) {}
    private record PurchaseSource(long id, String messageId) {}
    private record PurchaseWindow(PurchaseEvidence evidence, long intakeStart, boolean recovered) {}
    private record PurchaseBoundary(Instant instant, long sourceCutoff, boolean recovered) {}
    private record Proof(Conversation conversation, List<Source> sources, String accountId, long generation,
            Instant integrationUpdatedAt, UUID requestId) {
        long cutoff() { return sources.stream().mapToLong(Source::id).max().orElseThrow(); }
        Instant occurredCutoff() { return sources.stream().map(Source::occurredAt).max(Instant::compareTo).orElseThrow(); }
        boolean newPurchase() { return sources.stream().filter(Source::semantic).anyMatch(source -> NEW_PURCHASE.matcher(normalizeConfirmation(source.text())).find()); }
    }

    /** Called after the existing durable claim, inside its conversation lock/transaction. */
    @Transactional
    public ContextResponse context(ContextRequest request) {
        try {
            Proof proof = proof(request);
            Draft draft = draft(request.sellerId(), request.conversationId());
            if (draft != null && draft.orderId() != null) {
                ContextResponse current = evaluate(request, proof, draft);
                if ("CONSUMED".equals(current.status())) return current;
                // A fresh turn cannot accidentally become a review of the completed order.
                // Keep A intact until a semantic new-purchase proposal validates this evidence.
                try {
                    PurchaseWindow window = purchaseWindow(proof, draft);
                    return new ContextResponse("NONE", null, null, null, null, "CHECKOUT_NEW_PURCHASE_REQUIRED",
                            null, false, window.evidence(), window.recovered() ? "VERIFIED" : null);
                } catch (ResponseStatusException unavailable) {
                    stage("INSTAGRAM_CHECKOUT_SUCCESSOR_RECOVERY", request.sellerId(), request.conversationId(),
                            request.requestId(), draft.checkoutId(), "REQUIRED");
                    return ContextResponse.recoveryRequired(unavailable.getReason());
                }
            }
            // Only a current, persisted purchase act starts intake. Historic delivery data
            // does not become a new draft merely because a model emits prepare_checkout.
            long currentIntake = currentIntakeStart(proof);
            if (currentIntake > 0 && !(draft != null && samePreparationSource(request, proof, draft))
                    && (draft == null || proof.newPurchase() || draft.cancelledAt() != null
                    || draft.generation() != proof.generation() || draft.createdAt().isBefore(Instant.now(clock).minus(Duration.ofHours(24))))) {
                draft = new Draft(null, proof.conversation().getIntegrationId(), proof.generation(), null,
                        currentIntake, proof.cutoff(), null, null, Instant.now(clock), null, null, null, null, List.of(), null, null, List.of());
                store(request.sellerId(), request.conversationId(), draft);
            }
            return evaluate(request, proof, draft);
        } catch (ResponseStatusException unavailable) {
            // Checkout readiness must not make an otherwise valid conversational claim fail.
            return ContextResponse.none(unavailable.getReason());
        }
    }

    @Transactional
    public ContextResponse prepare(PrepareRequest request) {
        Proof proof = proof(request.contextRequest());
        Draft prior = draft(request.sellerId(), request.conversationId());
        boolean semanticPurchase = request.purchaseIntent() != null || request.purchaseEvidence() != null;
        // Initial selection is bound by proof() to the owned, current GENERATING
        // customer ingress. Successors still require the consumed-purchase window.
        boolean initialSemanticPurchase = request.purchaseIntent() != null && request.purchaseEvidence() == null
                && (prior == null || prior.orderId() == null && prior.purchaseEvidence() == null);
        boolean repeatedPurchase = false;
        PurchaseWindow window = null;
        if (!semanticPurchase && prior != null && prior.orderId() != null && needsLegacyRecovery(prior))
            throw newPurchaseRejected(proof, prior, "LEGACY_SUCCESSOR_REQUIRES_SEMANTIC_PROPOSAL");
        if (initialSemanticPurchase) {
            if (!request.purchaseIntent().newPurchase()) throw rejected("CHECKOUT_PURCHASE_INTENT_REQUIRED");
            repeatedPurchase = prior != null && samePreparationSource(request.contextRequest(), proof, prior);
        } else if (semanticPurchase) {
            if (request.purchaseIntent() == null || !request.purchaseIntent().newPurchase()
                    || !validPurchaseEvidence(request.purchaseEvidence()) || prior == null)
                throw newPurchaseRejected(proof, prior, "INVALID_PURCHASE_PROPOSAL");
            if (prior.orderId() != null) {
                window = purchaseWindow(proof, prior);
                if (!window.evidence().equals(request.purchaseEvidence()))
                    throw newPurchaseRejected(proof, prior, "PURCHASE_EVIDENCE_MISMATCH");
            } else {
                // Only the exact, equivalent originating request can repeat preparation.
                // A stale proposal for consumed A must never replace a pending B.
                repeatedPurchase = request.purchaseEvidence().equals(prior.purchaseEvidence()) && samePreparationSource(request.contextRequest(), proof, prior);
                if (!repeatedPurchase) throw newPurchaseRejected(proof, prior, "PENDING_CHECKOUT_SOURCE_MISMATCH");
            }
        } else if (prior != null && prior.orderId() != null) {
            if (!proof.newPurchase()) throw newPurchaseRejected(proof, prior, "NEW_PURCHASE_NOT_ESTABLISHED");
            // Legacy wording still proposes a new quote, but cannot bypass chronology/provenance.
            window = purchaseWindow(proof, prior);
        } else if (prior != null && prior.purchaseEvidence() != null && samePreparationSource(request.contextRequest(), proof, prior)) {
            repeatedPurchase = true;
        }
        requireField(request.deliveryName(), "CHECKOUT_NAME_REQUIRED");
        requireField(request.shippingCity(), "CHECKOUT_CITY_REQUIRED");
        requireField(request.shippingAddress(), "CHECKOUT_ADDRESS_REQUIRED");
        String phone = validatedPhone(request.deliveryPhone(), proof);
        boolean reusable = prior != null && prior.orderId() == null && prior.cancelledAt() == null
                && prior.integrationId().equals(proof.conversation().getIntegrationId()) && prior.generation() == proof.generation()
                && prior.createdAt().isAfter(Instant.now(clock).minus(Duration.ofHours(24))) && !proof.newPurchase();
        long intakeStart = window != null && semanticPurchase ? window.intakeStart()
                : repeatedPurchase || reusable ? prior.intakeStart()
                : initialSemanticPurchase ? proof.sources().stream().filter(Source::semantic).mapToLong(Source::id).min().orElse(0)
                : currentIntakeStart(proof);
        if (intakeStart < 1) throw rejected("CHECKOUT_PURCHASE_INTENT_REQUIRED");
        List<String> phoneTexts = currentPurchasePhoneTexts(request.sellerId(), request.conversationId(), proof, intakeStart);
        if (!phoneProvidedByCustomer(phoneTexts, phone) && !previouslyVerifiedInstagramDeliveryPhone(proof, prior, phoneTexts, phone))
            throw rejected("CHECKOUT_PHONE_NOT_PROVIDED");
        if (request.items() == null || request.items().isEmpty() || request.items().size() > 20)
            throw rejected("INVALID_PRODUCT");
        if (repeatedPurchase) {
            if (!samePreparedPurchase(request, prior, phone)) throw rejected("CHECKOUT_REVIEW_CHANGED");
            return awaitingConfirmation(prior);
        }
        OrderItemPreparationService.PreparedOrder prepared;
        try {
            prepared = itemPreparation.prepare(request.sellerId(), request.items(),
                    OrderItemPreparationService.CatalogRequirement.REQUIRE_PRODUCT_ID);
            itemPreparation.requireAvailable(prepared);
        } catch (OrderItemPreparationService.InvalidItemException invalid) {
            throw rejected(invalid.code());
        } catch (InsufficientStockException unavailable) {
            throw rejected("OUT_OF_STOCK");
        }
        List<OrderDTOs.OrderItemRequest> quoted = prepared.items().stream().map(item ->
                new OrderDTOs.OrderItemRequest(item.productId(), item.productName(), item.quantity(), item.agreedUnitPrice())).toList();
        BigDecimal total = prepared.total();
        UUID checkoutId = UUID.randomUUID();
        OrderCommand command = new OrderCommand(request.deliveryName().trim(), phone, request.shippingCity().trim(),
                request.shippingAddress().trim(), List.copyOf(quoted), "checkout:" + checkoutId);
        String summary = summary(command, total, request.language());
        if (summary.getBytes(StandardCharsets.UTF_8).length > 1000) throw rejected("CHECKOUT_SUMMARY_TOO_LONG");
        if (!summary.equals(CustomerMessageSanitizer.forCustomer(summary))) throw rejected("CHECKOUT_SUMMARY_UNAVAILABLE");
        Draft draft = new Draft(checkoutId, proof.conversation().getIntegrationId(), proof.generation(), request.requestId(),
                intakeStart, proof.cutoff(), summary, command, Instant.now(clock), null, null, prepared.catalogPrices(), null, List.of(),
                null, window == null ? null : window.evidence(), List.of());
        store(request.sellerId(), request.conversationId(), draft);
        stage("INSTAGRAM_CHECKOUT_PREPARED", request.sellerId(), request.conversationId(), request.requestId(), checkoutId, "AWAITING_CONFIRMATION");
        return new ContextResponse("AWAITING_CONFIRMATION", checkoutId, command, summary, null, "CHECKOUT_CONFIRMATION_REQUIRED", request.requestId(), false);
    }

    /** Authorizes and returns only stored command data inside the OrderService transaction. */
    @Transactional
    public OrderDTOs.CreateOrderRequest authorize(OrderDTOs.CreateOrderRequest request) {
        if (request.checkoutId() == null || request.sourceMessageId() == null || request.requestId() == null)
            throw rejected("CHECKOUT_NOT_READY");
        ContextRequest context = new ContextRequest(request.sellerId(), request.conversationId(), request.sourceMessageId(), request.requestId());
        Proof proof = proof(context);
        Draft draft = draft(request.sellerId(), request.conversationId());
        if (draft == null || !request.checkoutId().equals(draft.checkoutId())) throw rejected("CHECKOUT_NOT_READY");
        ContextResponse eligibility = evaluate(context, proof, draft);
        if (!("READY".equals(eligibility.status()) || "CONSUMED".equals(eligibility.status())))
            throw rejected(eligibility.reason() == null ? "CHECKOUT_NOT_READY" : eligibility.reason());
        // A consumed command is resolved by the existing order idempotency barrier without requiring current stock.
        if (draft.orderId() == null) {
            for (OrderDTOs.OrderItemRequest item : draft.command().items().stream()
                    .sorted(java.util.Comparator.comparing(value -> value.productId().toString())).toList()) {
                Product product = products.findByIdForUpdate(item.productId())
                        .orElseThrow(() -> rejected("INVALID_PRODUCT"));
                if (!request.sellerId().equals(product.getSellerId())) throw rejected("INVALID_PRODUCT");
                // Old drafts have no snapshot and quoted catalog price as the agreed price.
                // New discounted drafts retain the original base price independently.
                BigDecimal quotedCatalogPrice = draft.catalogPrices() == null ? item.agreedUnitPrice()
                        : draft.catalogPrices().stream().filter(snapshot -> snapshot != null && item.productId().equals(snapshot.productId()))
                                .map(OrderItemPreparationService.CatalogPriceSnapshot::catalogPrice).findFirst()
                                .orElseThrow(() -> rejected("CHECKOUT_NOT_READY"));
                if (product.getPrice() == null || quotedCatalogPrice == null
                        || product.getPrice().compareTo(quotedCatalogPrice) != 0) throw rejected("PRICE_CHANGED");
            }
        }
        OrderCommand command = draft.command();
        stage("INSTAGRAM_CHECKOUT_READY", request.sellerId(), request.conversationId(), request.requestId(), draft.checkoutId(), eligibility.status());
        return new OrderDTOs.CreateOrderRequest(request.sellerId(), request.conversationId(), command.idempotencyKey(),
                command.deliveryName(), command.deliveryPhone(), null, command.shippingCity(), command.shippingAddress(),
                null, null, null, null, command.items(), "AI", draft.checkoutId(), request.sourceMessageId(), request.requestId());
    }

    @Transactional
    public void consume(OrderDTOs.CreateOrderRequest request, OrderDTOs.OrderResponse response) {
        Draft draft = draft(request.sellerId(), request.conversationId());
        if (draft == null || !request.checkoutId().equals(draft.checkoutId()) || response.id() == null
                || (draft.orderId() == null && response.status() != OrderStatus.CONFIRMED)
                || (draft.orderId() != null && !draft.orderId().equals(response.id()))
                || !request.sellerId().equals(response.sellerId()) || !request.conversationId().equals(response.conversationId()))
            throw rejected("CHECKOUT_RECEIPT_INVALID");
        store(request.sellerId(), request.conversationId(), new Draft(draft.checkoutId(), draft.integrationId(), draft.generation(),
                draft.summaryRequestId(), draft.intakeStart(), draft.sourceCutoff(), draft.summary(), draft.command(), draft.createdAt(), response.id(), null,
                draft.catalogPrices(), draft.approval(), draft.approvedSourceIds(),
                draft.orderId() == null ? Instant.now(clock) : draft.consumedAt(), draft.purchaseEvidence(), reviewedSources(draft)));
        stage("INSTAGRAM_ORDER_RECEIPT", request.sellerId(), request.conversationId(), request.requestId(), draft.checkoutId(), response.status().name());
    }

    /** Nonmutating model proposal is bound to current DB evidence under the same conversation lock. */
    @Transactional
    public ContextResponse review(ReviewRequest request) {
        if (request.decision() == null || !request.decision().consistent()) throw rejected("CHECKOUT_CONFIRMATION_REQUIRED");
        Proof proof = proof(request.contextRequest());
        Draft draft = draft(request.sellerId(), request.conversationId());
        if (draft == null || !request.checkoutId().equals(draft.checkoutId())
                || !request.summaryRequestId().equals(draft.summaryRequestId())) throw rejected("CHECKOUT_NOT_READY");
        ContextResponse current = evaluate(request.contextRequest(), proof, draft);
        if (!current.confirmationEligible()) throw rejected(current.reason());
        String intent = request.decision().intent();
        if (!"CONFIRM_ORDER".equals(intent)) {
            // Interpretation of a consumed checkout never amends/cancels its actual order.
            if (draft.orderId() != null) return ContextResponse.none("CHECKOUT_NEW_PURCHASE_REQUIRED");
            if ("REJECT_ORDER".equals(intent)) {
                store(request.sellerId(), request.conversationId(), new Draft(draft.checkoutId(), draft.integrationId(), draft.generation(),
                        draft.summaryRequestId(), draft.intakeStart(), draft.sourceCutoff(), draft.summary(), draft.command(),
                        draft.createdAt(), null, Instant.now(clock), draft.catalogPrices(), null, List.of(), draft.consumedAt(), draft.purchaseEvidence(), List.of()));
                stage("CHECKOUT_REVIEW_REFUSED", request.sellerId(), request.conversationId(), request.requestId(), draft.checkoutId(), intent);
                return ContextResponse.none("CHECKOUT_CANCELLED");
            }
            if (Boolean.TRUE.equals(request.decision().requestedChanges())) {
                // Preserve current intake/contact provenance while retiring this quote/version.
                store(request.sellerId(), request.conversationId(), new Draft(null, draft.integrationId(), draft.generation(), null,
                        draft.intakeStart(), proof.cutoff(), null, null, draft.createdAt(), null, null, null, null, List.of(),
                        draft.consumedAt(), draft.purchaseEvidence(), List.of()));
                stage("CHECKOUT_REVIEW_REFUSED", request.sellerId(), request.conversationId(), request.requestId(), draft.checkoutId(), intent);
                return ContextResponse.none("CHECKOUT_NOT_READY");
            }
            List<Long> retained = approvedSources(draft).stream().filter(id -> !sourceIds(proof).contains(id)).toList();
            List<Long> reviewed = new ArrayList<>(reviewedSources(draft));
            sourceIds(proof).forEach(id -> { if (!reviewed.contains(id)) reviewed.add(id); });
            if (reviewed.size() > MAX_PURCHASE_SOURCES) throw rejected("CHECKOUT_REVIEW_CHANGED");
            store(request.sellerId(), request.conversationId(), new Draft(draft.checkoutId(), draft.integrationId(), draft.generation(),
                    draft.summaryRequestId(), draft.intakeStart(), draft.sourceCutoff(), draft.summary(), draft.command(), draft.createdAt(),
                    null, null, draft.catalogPrices(), null, retained, draft.consumedAt(), draft.purchaseEvidence(), List.copyOf(reviewed)));
            stage("CHECKOUT_REVIEW_REFUSED", request.sellerId(), request.conversationId(), request.requestId(), draft.checkoutId(), intent);
            return new ContextResponse("AWAITING_CONFIRMATION", draft.checkoutId(), draft.command(), draft.summary(), null,
                    "CHECKOUT_CONFIRMATION_REQUIRED", draft.summaryRequestId(), false);
        }
        List<Long> covered = new ArrayList<>(approvedSources(draft));
        sourceIds(proof).forEach(id -> { if (!covered.contains(id)) covered.add(id); });
        if (covered.size() > 200) throw rejected("CHECKOUT_REVIEW_CHANGED");
        Approval approval = new Approval(draft.checkoutId(), draft.summaryRequestId(), sentRecapId(request.contextRequest(), draft),
                request.requestId(), request.sourceMessageId(), sourceIds(proof), proof.conversation().getIntegrationId(), proof.generation());
        Draft approved = new Draft(draft.checkoutId(), draft.integrationId(), draft.generation(), draft.summaryRequestId(),
                draft.intakeStart(), draft.sourceCutoff(), draft.summary(), draft.command(), draft.createdAt(), draft.orderId(),
                draft.cancelledAt(), draft.catalogPrices(), approval, List.copyOf(covered), draft.consumedAt(), draft.purchaseEvidence(), reviewedSources(draft));
        store(request.sellerId(), request.conversationId(), approved);
        stage("CHECKOUT_REVIEW_AUTHORIZED", request.sellerId(), request.conversationId(), request.requestId(), draft.checkoutId(), intent);
        return evaluate(request.contextRequest(), proof, approved);
    }

    private ContextResponse evaluate(ContextRequest request, Proof proof, Draft draft) {
        if (draft == null) return ContextResponse.none("CHECKOUT_NOT_READY");
        if (draft.cancelledAt() != null) return ContextResponse.none("CHECKOUT_CANCELLED");
        if (draft.checkoutId() == null) return ContextResponse.none("CHECKOUT_NOT_READY");
        if (!draft.integrationId().equals(proof.conversation().getIntegrationId()) || draft.generation() != proof.generation())
            return ContextResponse.none("CHECKOUT_CONNECTION_CHANGED");
        if (draft.createdAt().isBefore(Instant.now(clock).minus(Duration.ofHours(24))))
            return ContextResponse.none("CHECKOUT_EXPIRED");
        Long recapId = sentRecapId(request, draft);
        boolean eligible = recapId != null && proof.sources().stream().allMatch(source -> source.semantic()
                && source.id() > draft.sourceCutoff() && !reviewedSources(draft).contains(source.id()));
        if (eligible) {
            if (!freshAfterReviewedSources(request, proof, draft))
                return new ContextResponse("AWAITING_CONFIRMATION", draft.checkoutId(), draft.command(), draft.summary(), null,
                        "CHECKOUT_REVIEW_CHANGED", draft.summaryRequestId(), false);
            List<Long> intervening = jdbc.queryForList("""
                    SELECT id FROM conversation_messages WHERE seller_id=? AND conversation_id=? AND role='CUSTOMER'
                        AND id>? AND id<? AND (source_kind='SUPPORTED_TEXT' OR (source_kind IS NULL AND content<>?))
                    """, Long.class, request.sellerId(), request.conversationId(), recapId, proof.sources().get(0).id(),
                    InstagramSourceMetadata.LEGACY_ATTACHMENT_PLACEHOLDER);
            if (intervening.stream().anyMatch(id -> !approvedSources(draft).contains(id) && !reviewedSources(draft).contains(id)))
                return new ContextResponse("AWAITING_CONFIRMATION", draft.checkoutId(), draft.command(), draft.summary(), null,
                        "CHECKOUT_REVIEW_CHANGED", draft.summaryRequestId(), false);
        }
        boolean bound = eligible && matchesApproval(request, proof, draft, recapId);
        if (bound && draft.orderId() != null) {
            Order order = orders.findBySellerIdAndId(request.sellerId(), draft.orderId()).orElse(null);
            if (order == null || !request.conversationId().equals(order.getConversationId())) return ContextResponse.none("CHECKOUT_RECEIPT_INVALID");
            return new ContextResponse("CONSUMED", draft.checkoutId(), draft.command(), null,
                    OrderDTOs.OrderResponse.fromEntity(order, true), "ALREADY_CONFIRMED", draft.summaryRequestId(), true);
        }
        return new ContextResponse(bound ? "READY" : "AWAITING_CONFIRMATION", draft.checkoutId(), draft.command(), draft.summary(), null,
                bound ? "CHECKOUT_READY" : "CHECKOUT_CONFIRMATION_REQUIRED", draft.summaryRequestId(), eligible);
    }

    private static List<Long> sourceIds(Proof proof) { return proof.sources().stream().map(Source::id).toList(); }
    private static List<Long> approvedSources(Draft draft) {
        return draft.approvedSourceIds() == null ? List.of() : draft.approvedSourceIds();
    }
    private static List<Long> reviewedSources(Draft draft) {
        return draft.reviewedSourceIds() == null ? List.of() : draft.reviewedSourceIds();
    }
    private boolean freshAfterReviewedSources(ContextRequest request, Proof proof, Draft draft) {
        List<Long> reviewed = reviewedSources(draft);
        if (reviewed.isEmpty()) return true;
        if (reviewed.size() > MAX_PURCHASE_SOURCES || reviewed.stream().anyMatch(id -> id == null || id <= 0)
                || reviewed.stream().distinct().count() != reviewed.size()) return false;
        List<Object> arguments = new ArrayList<>(List.of(request.sellerId(), request.conversationId(),
                proof.conversation().getIntegrationId(), InstagramSourceMetadata.LEGACY_ATTACHMENT_PLACEHOLDER));
        arguments.addAll(reviewed);
        List<Instant> timestamps = jdbc.query("""
                SELECT occurred_at FROM conversation_messages WHERE seller_id=? AND conversation_id=?
                    AND integration_id=? AND role='CUSTOMER'
                    AND (source_kind='SUPPORTED_TEXT' OR (source_kind IS NULL AND content<>?))
                    AND id IN (%s)
                """.formatted(String.join(",", reviewed.stream().map(id -> "?").toList())), (rs, row) -> {
                    var timestamp = rs.getTimestamp("occurred_at");
                    return timestamp == null ? null : timestamp.toInstant();
                }, arguments.toArray());
        if (timestamps.size() != reviewed.size() || timestamps.stream().anyMatch(timestamp -> timestamp == null)) return false;
        Instant boundary = timestamps.stream().max(Instant::compareTo).orElseThrow();
        return proof.sources().stream().allMatch(source -> source.occurredAt().isAfter(boundary));
    }
    private boolean matchesApproval(ContextRequest request, Proof proof, Draft draft, long recapId) {
        Approval a = draft.approval();
        return a != null && draft.checkoutId().equals(a.checkoutId()) && draft.summaryRequestId().equals(a.summaryRequestId())
                && recapId == a.recapId() && request.requestId().equals(a.requestId())
                && request.sourceMessageId().equals(a.sourceMessageId()) && sourceIds(proof).equals(a.sourceIds())
                && proof.conversation().getIntegrationId().equals(a.integrationId()) && proof.generation() == a.generation();
    }
    private Long sentRecapId(ContextRequest request, Draft draft) {
        return jdbc.queryForObject("""
                SELECT MAX(m.id) FROM conversation_messages m WHERE m.seller_id=? AND m.conversation_id=?
                    AND m.role='AI' AND m.ai_request_id=? AND m.delivery_status='SENT' AND m.content=?
                    AND EXISTS(SELECT 1 FROM conversation_messages confirmation WHERE confirmation.seller_id=m.seller_id
                        AND confirmation.conversation_id=m.conversation_id AND confirmation.role='CUSTOMER'
                        AND confirmation.ai_request_id=? AND confirmation.id>m.id AND confirmation.created_at>m.ai_updated_at)
                    AND NOT EXISTS(SELECT 1 FROM conversation_messages current_source WHERE current_source.seller_id=m.seller_id
                        AND current_source.conversation_id=m.conversation_id AND current_source.role='CUSTOMER'
                        AND current_source.ai_request_id=? AND current_source.occurred_at<=m.ai_updated_at)
                """, Long.class, request.sellerId(), request.conversationId(), draft.summaryRequestId(), draft.summary(),
                request.requestId(), request.requestId());
    }

    private Proof proof(ContextRequest request) {
        Conversation conversation = conversations.lockBySellerIdAndId(request.sellerId(), request.conversationId())
                .orElseThrow(() -> rejected("CHECKOUT_SOURCE_UNAVAILABLE"));
        if (!conversation.isInstagram() || !(MessageClassifier.AI_HANDLING.equals(conversation.getStatus())
                || MessageClassifier.HOT_LEAD.equals(conversation.getStatus()))) throw rejected("CHECKOUT_SOURCE_UNAVAILABLE");
        var integration = jdbc.queryForList("""
                SELECT provider_account_id,connection_generation,updated_at FROM seller_integrations
                WHERE id=? AND seller_id=? AND provider='INSTAGRAM' AND status='CONNECTED'
                    AND (token_expires_at>NOW() OR token_non_expiring)
                FOR SHARE
                """, conversation.getIntegrationId(), request.sellerId());
        if (integration.isEmpty()) throw rejected("CHECKOUT_CONNECTION_CHANGED");
        List<Source> sources = jdbc.query("""
                SELECT id,provider_message_id,content,ai_processing_status,source_kind,occurred_at,ai_updated_at FROM conversation_messages
                WHERE seller_id=? AND conversation_id=? AND integration_id=? AND ai_request_id=? AND role='CUSTOMER'
                ORDER BY id
                """, (rs, row) -> {
            if (!"GENERATING".equals(rs.getString("ai_processing_status"))) throw rejected("CHECKOUT_SOURCE_UNAVAILABLE");
            if (rs.getTimestamp("ai_updated_at") == null || rs.getTimestamp("ai_updated_at").toInstant()
                    .isBefore(Instant.now(clock).minus(Duration.ofMinutes(5)))) throw rejected("CHECKOUT_SOURCE_UNAVAILABLE");
            if (row == 0 && !request.sourceMessageId().equals(rs.getString("provider_message_id"))) throw rejected("CHECKOUT_SOURCE_UNAVAILABLE");
            String kind = rs.getString("source_kind"), content = rs.getString("content");
            if (rs.getTimestamp("occurred_at").toInstant().isAfter(Instant.now(clock).plusSeconds(5)))
                throw rejected("CHECKOUT_SOURCE_UNAVAILABLE");
            return new Source(rs.getLong("id"), content, "SUPPORTED_TEXT".equals(kind)
                    || (kind == null && !InstagramSourceMetadata.LEGACY_ATTACHMENT_PLACEHOLDER.equals(content)),
                    rs.getTimestamp("occurred_at").toInstant());
        }, request.sellerId(), request.conversationId(), conversation.getIntegrationId(), request.requestId());
        if (sources.isEmpty() || sources.stream().noneMatch(Source::semantic)) throw rejected("CHECKOUT_SOURCE_UNAVAILABLE");
        Boolean newer = jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM conversation_messages WHERE seller_id=? AND conversation_id=? AND role='CUSTOMER'
                    AND id>? AND (source_kind='SUPPORTED_TEXT' OR (source_kind IS NULL AND content<>?)))
                """, Boolean.class, request.sellerId(), request.conversationId(), sources.get(sources.size()-1).id(),
                InstagramSourceMetadata.LEGACY_ATTACHMENT_PLACEHOLDER);
        if (Boolean.TRUE.equals(newer)) throw rejected("CHECKOUT_SOURCE_SUPERSEDED");
        return new Proof(conversation, sources, (String) integration.get(0).get("provider_account_id"),
                ((Number) integration.get(0).get("connection_generation")).longValue(),
                ((java.sql.Timestamp) integration.get(0).get("updated_at")).toInstant(), request.requestId());
    }

    private static boolean validPurchaseEvidence(PurchaseEvidence evidence) {
        return evidence != null && evidence.previousCheckoutId() != null && evidence.sourceMessageIds() != null
                && !evidence.sourceMessageIds().isEmpty() && evidence.sourceMessageIds().size() <= MAX_PURCHASE_SOURCES
                && evidence.sourceMessageIds().stream().allMatch(id -> StringUtils.hasText(id) && id.length() <= 512)
                && evidence.sourceMessageIds().stream().distinct().count() == evidence.sourceMessageIds().size();
    }

    private boolean samePreparationSource(ContextRequest request, Proof proof, Draft draft) {
        return draft.checkoutId() != null && draft.cancelledAt() == null && draft.approval() == null
                && request.requestId().equals(draft.summaryRequestId()) && proof.cutoff() == draft.sourceCutoff()
                && draft.integrationId().equals(proof.conversation().getIntegrationId()) && draft.generation() == proof.generation()
                && draft.createdAt().isAfter(Instant.now(clock).minus(Duration.ofHours(24)));
    }

    /** Rebuild the complete source window from durable customer messages under proof's conversation lock. */
    private PurchaseWindow purchaseWindow(Proof proof, Draft consumed) {
        if (!consumed.integrationId().equals(proof.conversation().getIntegrationId()) || consumed.generation() != proof.generation())
            throw rejected("CHECKOUT_CONNECTION_CHANGED");
        PurchaseBoundary fence = needsLegacyRecovery(consumed) ? legacyPurchaseBoundary(proof, consumed)
                : new PurchaseBoundary(consumptionBoundary(proof, consumed),
                        approvedSources(consumed).stream().mapToLong(Long::longValue).max()
                                .orElseThrow(() -> newPurchaseRejected(proof, consumed, "PREVIOUS_APPROVAL_UNAVAILABLE")), false);
        Instant boundary = fence.instant();
        Instant earliest = fence.recovered() && boundary.isBefore(Instant.now(clock).minus(Duration.ofMinutes(5)))
                ? Instant.now(clock).minus(Duration.ofMinutes(5)) : boundary;
        List<PurchaseSource> sources = jdbc.query("""
                SELECT id,provider_message_id FROM conversation_messages
                WHERE seller_id=? AND conversation_id=? AND integration_id=? AND role='CUSTOMER'
                    AND id>? AND id<=? AND occurred_at>? AND created_at>? AND occurred_at<=?
                    AND (source_kind='SUPPORTED_TEXT' OR (source_kind IS NULL AND content<>?))
                ORDER BY id LIMIT ?
                """, (rs, row) -> new PurchaseSource(rs.getLong("id"), rs.getString("provider_message_id")),
                proof.conversation().getSellerId(), proof.conversation().getId(), proof.conversation().getIntegrationId(),
                fence.sourceCutoff(), proof.cutoff(), java.sql.Timestamp.from(earliest), java.sql.Timestamp.from(boundary),
                java.sql.Timestamp.from(proof.occurredCutoff()), InstagramSourceMetadata.LEGACY_ATTACHMENT_PLACEHOLDER,
                MAX_PURCHASE_SOURCES + 1);
        PurchaseEvidence evidence = new PurchaseEvidence(consumed.checkoutId(), sources.stream().map(PurchaseSource::messageId).toList());
        if (!validPurchaseEvidence(evidence))
            throw newPurchaseRejected(proof, consumed, "PURCHASE_WINDOW_UNAVAILABLE");
        if (proof.sources().stream().filter(Source::semantic)
                .anyMatch(source -> sources.stream().noneMatch(candidate -> candidate.id() == source.id())))
            throw newPurchaseRejected(proof, consumed, "PURCHASE_SOURCE_OUTSIDE_WINDOW");
        if (fence.recovered()) stage("INSTAGRAM_CHECKOUT_SUCCESSOR_RECOVERY", proof.conversation().getSellerId(),
                proof.conversation().getId(), proof.requestId(), consumed.checkoutId(), "VERIFIED");
        return new PurchaseWindow(evidence, sources.get(0).id(), fence.recovered());
    }

    private static boolean needsLegacyRecovery(Draft consumed) {
        return approvedSources(consumed).isEmpty() || consumed.consumedAt() == null && consumed.approval() == null;
    }

    private PurchaseBoundary legacyPurchaseBoundary(Proof proof, Draft consumed) {
        Order order = orders.findBySellerIdAndId(proof.conversation().getSellerId(), consumed.orderId())
                .orElseThrow(() -> rejected("CHECKOUT_RECEIPT_INVALID"));
        Instant now = Instant.now(clock);
        if (!proof.conversation().getSellerId().equals(order.getSellerId())
                || !proof.conversation().getId().equals(order.getConversationId())
                || order.getStatus() != OrderStatus.CONFIRMED || consumed.checkoutId() == null || consumed.command() == null
                || !("checkout:" + consumed.checkoutId()).equals(order.getIdempotencyKey())
                || !order.getIdempotencyKey().equals(consumed.command().idempotencyKey())
                || consumed.createdAt() == null || order.getCreatedAt() == null || consumed.createdAt().isAfter(order.getCreatedAt())
                || order.getCreatedAt().isAfter(now) || consumed.intakeStart() < 1 || consumed.sourceCutoff() < consumed.intakeStart()
                || consumed.consumedAt() != null && (consumed.consumedAt().isBefore(order.getCreatedAt()) || consumed.consumedAt().isAfter(now)))
            throw newPurchaseRejected(proof, consumed, "LEGACY_ORDER_UNVERIFIABLE");
        var orderCreated = java.sql.Timestamp.from(order.getCreatedAt());
        List<PurchaseBoundary> markers = jdbc.query("""
                SELECT reply.id,GREATEST(reply.created_at,reply.occurred_at,reply.ai_updated_at) AS boundary
                FROM conversation_messages reply JOIN conversation_messages source
                    ON source.seller_id=reply.seller_id AND source.conversation_id=reply.conversation_id
                    AND source.integration_id=reply.integration_id AND source.provider_message_id=reply.source_message_id
                    AND source.ai_request_id=reply.ai_request_id AND source.role='CUSTOMER'
                WHERE reply.seller_id=? AND reply.conversation_id=? AND reply.integration_id=?
                    AND reply.role='AI' AND reply.delivery_status='SENT'
                    AND source.id>? AND source.id<reply.id
                    AND (source.source_kind='SUPPORTED_TEXT' OR (source.source_kind IS NULL AND source.content<>?))
                    AND source.created_at>=? AND source.created_at<=? AND source.occurred_at<=?
                    AND reply.created_at>=? AND reply.occurred_at>=? AND reply.ai_updated_at>=?
                    AND GREATEST(reply.created_at,reply.occurred_at,reply.ai_updated_at)<=?
                ORDER BY boundary DESC,reply.id DESC LIMIT 1
                """, (row, index) -> new PurchaseBoundary(row.getTimestamp("boundary").toInstant(), row.getLong("id"), true),
                proof.conversation().getSellerId(), proof.conversation().getId(), proof.conversation().getIntegrationId(),
                consumed.sourceCutoff(), InstagramSourceMetadata.LEGACY_ATTACHMENT_PLACEHOLDER,
                java.sql.Timestamp.from(consumed.createdAt()), orderCreated, orderCreated,
                orderCreated, orderCreated, orderCreated, java.sql.Timestamp.from(now));
        if (markers.isEmpty()) throw newPurchaseRejected(proof, consumed, "LEGACY_BOUNDARY_UNAVAILABLE");
        PurchaseBoundary marker = markers.get(0);
        Instant boundary = consumed.consumedAt() != null && consumed.consumedAt().isAfter(marker.instant())
                ? consumed.consumedAt() : marker.instant();
        return new PurchaseBoundary(boundary, marker.sourceCutoff(), true);
    }

    private Instant consumptionBoundary(Proof proof, Draft consumed) {
        Order order = orders.findBySellerIdAndId(proof.conversation().getSellerId(), consumed.orderId())
                .orElseThrow(() -> rejected("CHECKOUT_RECEIPT_INVALID"));
        if (!proof.conversation().getId().equals(order.getConversationId()) || consumed.command() == null
                || !consumed.command().idempotencyKey().equals(order.getIdempotencyKey())) throw rejected("CHECKOUT_RECEIPT_INVALID");
        Instant boundary = consumed.consumedAt();
        if (boundary == null) {
            // Legacy drafts have no consumption timestamp. Only the sent reply bound to
            // that consumed approval can establish a later boundary; quote time cannot.
            Approval approval = consumed.approval();
            if (approval == null) throw newPurchaseRejected(proof, consumed, "LEGACY_APPROVAL_UNAVAILABLE");
            java.sql.Timestamp sent = jdbc.queryForObject("""
                    SELECT MAX(ai_updated_at) FROM conversation_messages
                    WHERE seller_id=? AND conversation_id=? AND integration_id=? AND role='AI' AND delivery_status='SENT'
                        AND ai_request_id=? AND source_message_id=? AND created_at>=? AND ai_updated_at>=?
                    """, java.sql.Timestamp.class, proof.conversation().getSellerId(), proof.conversation().getId(),
                    proof.conversation().getIntegrationId(), approval.requestId(), approval.sourceMessageId(),
                    java.sql.Timestamp.from(order.getCreatedAt()), java.sql.Timestamp.from(order.getCreatedAt()));
            if (sent == null) throw newPurchaseRejected(proof, consumed, "LEGACY_RECEIPT_UNAVAILABLE");
            boundary = sent.toInstant();
        }
        if (boundary.isBefore(order.getCreatedAt()) || boundary.isAfter(Instant.now(clock).plusSeconds(5)))
            throw newPurchaseRejected(proof, consumed, "INVALID_CONSUMPTION_BOUNDARY");
        return boundary;
    }

    private static boolean samePreparedPurchase(PrepareRequest request, Draft draft, String phone) {
        OrderCommand command = draft.command();
        if (command == null || !command.deliveryName().equals(request.deliveryName().trim())
                || !command.deliveryPhone().equals(phone) || !command.shippingCity().equals(request.shippingCity().trim())
                || !command.shippingAddress().equals(request.shippingAddress().trim()) || request.items().size() != command.items().size())
            return false;
        for (int index = 0; index < request.items().size(); index++) {
            OrderDTOs.OrderItemRequest proposed = request.items().get(index), quoted = command.items().get(index);
            if (proposed == null || !quoted.productId().equals(proposed.productId()) || !quoted.quantity().equals(proposed.quantity()))
                return false;
            BigDecimal price = proposed.agreedUnitPrice();
            if (price == null && draft.catalogPrices() != null) price = draft.catalogPrices().stream()
                    .filter(snapshot -> quoted.productId().equals(snapshot.productId()))
                    .map(OrderItemPreparationService.CatalogPriceSnapshot::catalogPrice).findFirst().orElse(null);
            if (price == null || price.compareTo(quoted.agreedUnitPrice()) != 0) return false;
        }
        BigDecimal total = command.items().stream().map(item -> item.agreedUnitPrice().multiply(BigDecimal.valueOf(item.quantity())))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return draft.summary().equals(summary(command, total, request.language()));
    }

    private static ContextResponse awaitingConfirmation(Draft draft) {
        return new ContextResponse("AWAITING_CONFIRMATION", draft.checkoutId(), draft.command(), draft.summary(), null,
                "CHECKOUT_CONFIRMATION_REQUIRED", draft.summaryRequestId(), false);
    }

    private String validatedPhone(String raw, Proof proof) {
        if (!StringUtils.hasText(raw) || !PHONE_CHARS.matcher(raw).matches()) throw rejected("INSTAGRAM_CHECKOUT_PHONE_REQUIRED");
        String phone = PhoneNumberUtils.normalize(raw);
        if (!PhoneNumberUtils.isValid(phone) || raw.replaceAll("[^0-9]", "").chars().distinct().count() < 2
                || (phone.startsWith("212") && phone.length() == 12 && phone.substring(3).chars().distinct().count() < 2)
                || phone.equals(PhoneNumberUtils.normalize(proof.conversation().getProviderExternalId()))
                || phone.equals(PhoneNumberUtils.normalize(proof.accountId()))) throw rejected("INSTAGRAM_CHECKOUT_PHONE_REQUIRED");
        return phone;
    }

    private long currentIntakeStart(Proof proof) {
        return proof.sources().stream().filter(Source::semantic).filter(source -> purchaseIntake(source.text()))
                .mapToLong(Source::id).min().orElse(0);
    }
    private static boolean purchaseIntake(String text) {
        String normalized = normalizeConfirmation(text);
        return NEW_PURCHASE.matcher(normalized).find() || PURCHASE_INTAKE.matcher(normalized).find()
                || DARIJA_DELIVERY_INTAKE.matcher(normalized).matches();
    }
    private List<String> currentPurchasePhoneTexts(UUID sellerId, UUID conversationId, Proof proof, long intakeStart) {
        return jdbc.queryForList("""
                SELECT content FROM conversation_messages WHERE seller_id=? AND conversation_id=? AND role='CUSTOMER'
                    AND integration_id=? AND id>=? AND id<=? AND occurred_at<=?
                    AND occurred_at>=(SELECT occurred_at FROM conversation_messages intake
                        WHERE intake.seller_id=? AND intake.conversation_id=? AND intake.id=?)
                    AND (source_kind='SUPPORTED_TEXT' OR source_kind IS NULL) ORDER BY id DESC
                """, String.class, sellerId, conversationId, proof.conversation().getIntegrationId(), intakeStart, proof.cutoff(),
                java.sql.Timestamp.from(proof.occurredCutoff()), sellerId, conversationId, intakeStart);
    }
    private static boolean phoneProvidedByCustomer(List<String> texts, String phone) {
        for (String text : texts) {
            var candidate = PHONE_CANDIDATE.matcher(text);
            while (candidate.find()) if (phone.equals(PhoneNumberUtils.normalize(candidate.group()))) return true;
        }
        return false;
    }

    private boolean previouslyVerifiedInstagramDeliveryPhone(Proof proof, Draft prior, List<String> texts, String phone) {
        if (!proof.conversation().isInstagram() || prior == null || prior.cancelledAt() != null
                || !proof.conversation().getIntegrationId().equals(prior.integrationId()) || prior.generation() != proof.generation()
                || prior.checkoutId() == null || prior.command() == null) return false;
        for (String text : texts) {
            if (PHONE_REUSE_INVALIDATION.matcher(normalizeConfirmation(text)).find()) return false;
            var candidate = PHONE_CANDIDATE.matcher(text);
            while (candidate.find()) {
                String supplied = PhoneNumberUtils.normalize(candidate.group());
                if (PhoneNumberUtils.isValid(supplied) && !phone.equals(supplied)) return false;
            }
        }
        UUID previousCheckoutId = prior.orderId() != null ? prior.checkoutId()
                : validPurchaseEvidence(prior.purchaseEvidence()) ? prior.purchaseEvidence().previousCheckoutId() : null;
        if (previousCheckoutId == null) return false;
        String key = "checkout:" + previousCheckoutId;
        Order previous = orders.findBySellerIdAndIdempotencyKey(proof.conversation().getSellerId(), key).orElse(null);
        return previous != null && proof.conversation().getSellerId().equals(previous.getSellerId())
                && proof.conversation().getId().equals(previous.getConversationId()) && previous.getStatus() == OrderStatus.CONFIRMED
                && key.equals(previous.getIdempotencyKey()) && (prior.orderId() == null || prior.orderId().equals(previous.getId()))
                && phone.equals(PhoneNumberUtils.normalize(previous.getDeliveryPhone()));
    }

    private Draft draft(UUID sellerId, UUID conversationId) {
        String value = jdbc.queryForObject("SELECT checkout_context::text FROM conversations WHERE seller_id=? AND id=?",
                String.class, sellerId, conversationId);
        if (value == null) return null;
        try { return mapper.readValue(value, Draft.class); }
        catch (JsonProcessingException ignored) { throw rejected("CHECKOUT_NOT_READY"); }
    }
    private void store(UUID sellerId, UUID conversationId, Draft draft) {
        try {
            if (jdbc.update("UPDATE conversations SET checkout_context=CAST(? AS JSONB) WHERE seller_id=? AND id=?",
                    mapper.writeValueAsString(draft), sellerId, conversationId) != 1) throw rejected("CHECKOUT_SOURCE_UNAVAILABLE");
        } catch (JsonProcessingException ignored) { throw rejected("CHECKOUT_NOT_READY"); }
    }
    private static void requireField(String value, String reason) { if (!StringUtils.hasText(value)) throw rejected(reason); }
    private ResponseStatusException newPurchaseRejected(Proof proof, Draft draft, String subreason) {
        log.info("event=INSTAGRAM_NEW_PURCHASE_REJECTED seller_id={} conversation_id={} request_id={} checkout_id={} channel=INSTAGRAM result=BUSINESS_REJECTION reason=CHECKOUT_NEW_PURCHASE_REQUIRED subreason={} source_count={} semantic_text_count={}",
                proof.conversation().getSellerId(), proof.conversation().getId(), proof.requestId(),
                draft == null ? null : draft.checkoutId(), subreason, proof.sources().size(),
                proof.sources().stream().filter(Source::semantic).count());
        return rejected("CHECKOUT_NEW_PURCHASE_REQUIRED");
    }
    private static ResponseStatusException rejected(String reason) { return new ResponseStatusException(HttpStatus.CONFLICT, reason); }
    static String normalizeConfirmation(String value) {
        return Normalizer.normalize(value == null ? "" : value, Normalizer.Form.NFKD).toLowerCase(java.util.Locale.ROOT)
                .replaceAll("[\\p{M}\\u0640]", "").replace('أ', 'ا').replace('إ', 'ا').replace('آ', 'ا')
                .replaceAll("[\\p{P}\\p{S}]", " ").strip().replaceAll("\\s+", " ");
    }
    private static String summary(OrderCommand command, BigDecimal total, String language) {
        String items = String.join("\n", command.items().stream().map(item -> "• " + item.productName() + " × " + item.quantity()
                + " — " + item.agreedUnitPrice().toPlainString() + " MAD").toList());
        String masked = "••••" + command.deliveryPhone().substring(command.deliveryPhone().length() - 4);
        if ("ar".equals(language)) return "ملخص الطلب قبل التأكيد:\n" + items + "\nالمجموع: " + total.toPlainString()
                + " MAD\nالاسم: " + command.deliveryName() + "\nالهاتف: " + masked + "\nالمدينة: " + command.shippingCity()
                + "\nالعنوان: " + command.shippingAddress() + "\nواش نأكد ليك هاد الطلب؟";
        if ("en".equals(language)) return "Please review your order:\n" + items + "\nTotal: " + total.toPlainString()
                + " MAD\nName: " + command.deliveryName() + "\nPhone: " + masked + "\nCity: " + command.shippingCity()
                + "\nAddress: " + command.shippingAddress() + "\nDo you confirm this order?";
        return "Récapitulatif avant confirmation :\n" + items + "\nTotal : " + total.toPlainString()
                + " MAD\nNom : " + command.deliveryName() + "\nTéléphone : " + masked + "\nVille : " + command.shippingCity()
                + "\nAdresse : " + command.shippingAddress() + "\nConfirmez-vous cette commande ?";
    }
    private static void stage(String event, UUID seller, UUID conversation, UUID request, UUID checkout, String result) {
        log.info("event={} seller_id={} conversation_id={} request_id={} checkout_id={} channel=INSTAGRAM result={}",
                event, seller, conversation, request, checkout, result);
    }
}
