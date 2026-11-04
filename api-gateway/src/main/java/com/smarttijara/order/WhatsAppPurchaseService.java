package com.smarttijara.order;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.conversation.Conversation;
import com.smarttijara.conversation.ConversationRepository;
import com.smarttijara.conversation.ConversationService;
import com.smarttijara.conversation.MessageClassifier;
import com.smarttijara.common.CustomerMessageSanitizer;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

@Service
@RequiredArgsConstructor
@lombok.extern.slf4j.Slf4j
public class WhatsAppPurchaseService {
    private static final Duration LIFETIME = Duration.ofMinutes(30);
    private static final int SOURCE_LIMIT = 200;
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

    @Transactional
    public void recordCustomerSource(UUID sellerId, UUID conversationId, long epoch, String messageId,
            String text, Instant occurredAt) {
        recordCustomerSource(sellerId, conversationId, epoch, messageId, text, occurredAt, Instant.now(clock));
    }

    @Transactional
    public void recordCustomerSource(UUID sellerId, UUID conversationId, long epoch, String messageId,
            String text, Instant occurredAt, Instant receivedAt) {
        Conversation conversation = owned(sellerId, conversationId);
        State prior = read(sellerId, conversationId);
        String participantHash = participantHash(conversation);
        State state = prior.epoch() == epoch && participantHash.equals(prior.participantHash()) ? prior
                : new State("WHATSAPP", participantHash, epoch, prior.sequence(), prior.latestOccurredAt(), List.of(), null);
        if (!StringUtils.hasText(messageId) || messageId.length() > 512 || text == null || epoch < 0)
            throw rejected("PURCHASE_INVALID_SOURCE");
        if (state.sources().stream().anyMatch(source -> messageId.equals(source.messageId()))) return;
        Instant now = Instant.now(clock);
        boolean plausible = occurredAt != null && !occurredAt.isAfter(now.plusSeconds(5))
                && !occurredAt.isBefore(now.minus(LIFETIME));
        boolean complete = text.getBytes(StandardCharsets.UTF_8).length <= 4000;
        boolean eligible = complete && plausible && receivedAt != null && !receivedAt.isAfter(now)
                && !receivedAt.isBefore(now.minus(LIFETIME))
                && (state.latestOccurredAt() == null || occurredAt.isAfter(state.latestOccurredAt()));
        List<Source> sources = new ArrayList<>(state.sources());
        sources.add(new Source(state.sequence() + 1, messageId, bounded(text, 4000), occurredAt,
                receivedAt == null ? now : receivedAt, eligible));
        if (sources.size() > SOURCE_LIMIT) sources = new ArrayList<>(sources.subList(sources.size() - SOURCE_LIMIT, sources.size()));
        Instant watermark = plausible && (state.latestOccurredAt() == null || occurredAt.isAfter(state.latestOccurredAt()))
                ? occurredAt : state.latestOccurredAt();
        write(sellerId, conversationId, new State("WHATSAPP", participantHash, epoch, state.sequence() + 1, watermark,
                List.copyOf(sources), state.purchase()));
    }

    @Transactional
    public Response context(ContextRequest request) {
        State state = proof(request);
        Purchase purchase = state.purchase();
        if (purchase != null && !"CONSUMED".equals(purchase.status())
                && !purchase.createdAt().isAfter(Instant.now(clock).minus(LIFETIME))) {
            State expired = withPurchase(state, null);
            write(request.sellerId(), request.conversationId(), expired);
            return response(expired, latest(expired), "PURCHASE_EXPIRED", request.sellerId(), request.conversationId());
        }
        return response(state, latest(state), null, request.sellerId(), request.conversationId());
    }

    @Transactional
    public Response quote(QuoteRequest request) {
        State state = proof(request.context());
        Source source = latest(state);
        if (!source.eligible()) throw rejected("PURCHASE_STALE_SOURCE");
        Purchase prior = state.purchase();
        if (request.purchaseId() != null && orders.findBySellerIdAndIdempotencyKey(request.sellerId(), "wapp:" + request.purchaseId()).isPresent()) {
            if (prior != null && prior.purchaseId().equals(request.purchaseId()) && "CONSUMED".equals(prior.status()))
                return response(state, source, "PURCHASE_CONSUMED", request.sellerId(), request.conversationId());
            throw rejected("PURCHASE_CONSUMED");
        }
        if (prior != null && "CONSUMED".equals(prior.status()) && prior.purchaseId().equals(request.purchaseId()))
            return response(state, source, "PURCHASE_CONSUMED", request.sellerId(), request.conversationId());
        if (request.items() == null || request.items().isEmpty() || request.items().size() > 20)
            throw rejected("PURCHASE_INVALID_BASKET");
        var prepared = pricing.prepare(request.sellerId(), request.items(), OrderItemPreparationService.CatalogRequirement.REQUIRE_PRODUCT_ID);
        pricing.requireAvailable(prepared);
        List<QuoteItem> items = quoteItems(prepared);
        String fingerprint = fingerprint(prepared);
        Delivery delivery = new Delivery(trim(request.deliveryName()), trim(request.deliveryPhone()),
                trim(request.shippingCity()), trim(request.shippingAddress()));
        boolean active = prior != null && !List.of("CONSUMED", "CANCELLED").contains(prior.status())
                && prior.createdAt().isAfter(Instant.now(clock).minus(LIFETIME));
        if (active && !pending(state).isEmpty()) throw rejected("PURCHASE_SOURCE_GAP");
        if (active && request.purchaseId() != null && !request.purchaseId().equals(prior.purchaseId()))
            throw rejected("PURCHASE_STATE_CHANGED");
        if (!active && request.purchaseId() != null) throw rejected("PURCHASE_NEW_ID_SERVER_GENERATED");
        boolean unchanged = active && prior.fingerprint().equals(fingerprint)
                && !changedExistingDelivery(prior.delivery(), delivery);
        boolean approved = unchanged && "APPROVED".equals(prior.status());
        log.info("event=WA_PURCHASE_QUOTE state_before={} state_after={} source_sequence={} fingerprint_equal={} delivery_replaced={} delivery_added={}",
                prior == null ? "NONE" : prior.status(), approved ? "APPROVED" : "QUOTED", source.sequence(),
                active && prior.fingerprint().equals(fingerprint), active && changedExistingDelivery(prior.delivery(), delivery),
                active && addedDelivery(prior.delivery(), delivery));
        UUID purchaseId = active ? prior.purchaseId() : UUID.randomUUID();
        if (!active && prior != null && prior.purchaseId().equals(purchaseId)) throw rejected("PURCHASE_NEW_ID_REQUIRED");
        Purchase purchase = new Purchase(purchaseId, fingerprint, items, money(prepared.subtotal()),
                money(prepared.discount()), money(prepared.total()), unchanged && prior.presentedAt() != null
                        ? prior.summary() : summary(items, prepared.discount(), prepared.total()),
                active ? prior.createdAt() : Instant.now(clock), unchanged ? prior.presentedAt() : null,
                approved ? "APPROVED" : "QUOTED", approved ? prior.approvalSourceMessageId() : null,
                unchanged ? prior.reviewedSequence() : state.sequence(),
                mergeDelivery(active ? prior.delivery() : null, delivery), null);
        State next = withPurchase(state, purchase);
        write(request.sellerId(), request.conversationId(), next);
        return response(next, source, approved ? null : "PURCHASE_CONFIRMATION_REQUIRED", request.sellerId(), request.conversationId());
    }

    @Transactional
    public Response review(ReviewRequest request) {
        State state = proof(request.context());
        Purchase purchase = requirePurchase(state, request.purchaseId(), request.fingerprint());
        if (List.of("CONSUMED", "CANCELLED").contains(purchase.status()))
            return response(state, latest(state), "PURCHASE_" + purchase.status(), request.sellerId(), request.conversationId());
        if (!List.of("APPROVE", "CONTINUE", "INVALIDATE", "CANCEL", "UNCLEAR").contains(request.decision()))
            throw rejected("PURCHASE_INVALID_DECISION");
        log.info("event=WA_PURCHASE_REVIEW_PROPOSED state={} decision={} source_sequence={} reviewed_sequence={} quote_presented={}",
                purchase.status(), request.decision(), latest(state).sequence(), purchase.reviewedSequence(), purchase.presentedAt() != null);
        List<Source> pending = pending(state);
        String target = StringUtils.hasText(request.reviewSourceMessageId()) ? request.reviewSourceMessageId() : request.sourceMessageId();
        boolean revoke = List.of("INVALIDATE", "CANCEL", "UNCLEAR").contains(request.decision());
        Source source = pending.isEmpty() && revoke && latest(state).sequence() == purchase.reviewedSequence()
                ? latest(state) : pending.isEmpty() ? null : pending.getFirst();
        if (source == null || !target.equals(source.messageId())
                || source.sequence() != purchase.reviewedSequence() + 1
                && !(revoke && source.sequence() == purchase.reviewedSequence() && source.sequence() == latest(state).sequence()))
            throw rejected("PURCHASE_SOURCE_GAP");
        boolean approve = "APPROVE".equals(request.decision());
        if (approve && (!source.eligible() || purchase.presentedAt() == null || source.occurredAt() == null
                || !source.occurredAt().isAfter(purchase.presentedAt()) || source.receivedAt() == null
                || !source.receivedAt().isAfter(purchase.presentedAt())))
            throw rejected("PURCHASE_APPROVAL_NOT_ELIGIBLE");
        if (!source.eligible() && !List.of("UNCLEAR", "INVALIDATE", "CANCEL").contains(request.decision()))
            throw rejected("PURCHASE_STALE_SOURCE");
        String status = switch (request.decision()) {
            case "APPROVE" -> "APPROVED";
            case "CONTINUE" -> purchase.status();
            case "CANCEL" -> "CANCELLED";
            default -> "QUOTED";
        };
        String approval = "APPROVED".equals(status)
                ? approve ? source.messageId() : purchase.approvalSourceMessageId() : null;
        Purchase nextPurchase = new Purchase(purchase.purchaseId(), purchase.fingerprint(), purchase.items(),
                purchase.subtotal(), purchase.discount(), purchase.total(), purchase.summary(), purchase.createdAt(),
                List.of("INVALIDATE", "UNCLEAR").contains(request.decision()) ? null : purchase.presentedAt(),
                status, approval, source.sequence(), purchase.delivery(), purchase.orderId());
        State next = withPurchase(state, nextPurchase);
        write(request.sellerId(), request.conversationId(), next);
        log.info("event=WA_PURCHASE_REVIEW_STORED state_before={} state_after={} decision={} source_sequence={}",
                purchase.status(), status, request.decision(), source.sequence());
        return response(next, latest(state), "APPROVED".equals(status) ? null : "PURCHASE_CONFIRMATION_REQUIRED", request.sellerId(), request.conversationId());
    }

    @Transactional
    public void summarySent(UUID sellerId, UUID conversationId, String text) {
        owned(sellerId, conversationId);
        State state = read(sellerId, conversationId);
        Purchase purchase = state.purchase();
        if (purchase == null || !"QUOTED".equals(purchase.status())) return;
        boolean exact = purchase.summary().equals(text);
        log.info("event=WA_PURCHASE_PRESENTATION state={} source_sequence={} canonical_equal={}",
                purchase.status(), latest(state).sequence(), exact);
        if (!exact && purchase.presentedAt() == null) return;
        Purchase next = new Purchase(purchase.purchaseId(), purchase.fingerprint(), purchase.items(), purchase.subtotal(),
                purchase.discount(), purchase.total(), purchase.summary(), purchase.createdAt(), exact ? Instant.now(clock) : null,
                exact ? purchase.status() : "QUOTED", null, purchase.reviewedSequence(), purchase.delivery(), null);
        write(sellerId, conversationId, withPurchase(state, next));
    }

    public boolean replyCurrent(UUID sellerId, UUID conversationId, String sourceMessageId) {
        Conversation conversation = owned(sellerId, conversationId);
        State state = read(sellerId, conversationId);
        return sourceMessageId != null && !state.sources().isEmpty()
                && sourceMessageId.equals(latest(state).messageId())
                && participantHash(conversation).equals(state.participantHash());
    }

    public OrderDTOs.CreateOrderRequest authorize(OrderDTOs.CreateOrderRequest request) {
        if (request.sellerId() == null || request.conversationId() == null || request.aiEpoch() == null
                || request.aiEpoch() < 0 || !StringUtils.hasText(request.sourceMessageId())) throw rejected("PURCHASE_SOURCE_REQUIRED");
        Conversation conversation = owned(request.sellerId(), request.conversationId());
        State state = read(request.sellerId(), request.conversationId());
        Purchase purchase = requirePurchase(state, request.purchaseId(), request.purchaseFingerprint());
        if ("CONSUMED".equals(purchase.status())) {
            boolean actualSource = state.sources().stream().anyMatch(source -> request.sourceMessageId().equals(source.messageId()));
            if (!participantHash(conversation).equals(state.participantHash()) || state.epoch() != request.aiEpoch()
                    || !actualSource || purchase.orderId() == null) throw rejected("PURCHASE_CONSUMED");
            orders.findBySellerIdAndIdempotencyKey(request.sellerId(), "wapp:" + purchase.purchaseId())
                    .filter(order -> purchase.orderId().equals(order.getId()) && request.conversationId().equals(order.getConversationId()))
                    .orElseThrow(() -> rejected("PURCHASE_CONSUMED"));
            return canonical(request, purchase);
        }
        state = proof(new ContextRequest(request.sellerId(), request.conversationId(), request.sourceMessageId(), request.aiEpoch()));
        if (!"APPROVED".equals(purchase.status()) || purchase.approvalSourceMessageId() == null
                || purchase.reviewedSequence() != state.sequence() || !latest(state).eligible())
            throw rejected("PURCHASE_CONFIRMATION_REQUIRED");
        Delivery supplied = new Delivery(trim(request.deliveryName()), trim(request.deliveryPhone()), trim(request.shippingCity()), trim(request.shippingAddress()));
        if (changedExistingDelivery(purchase.delivery(), supplied)) throw rejected("PURCHASE_DELIVERY_CHANGED");
        var prepared = pricing.prepare(request.sellerId(), request.getEffectiveItems(), OrderItemPreparationService.CatalogRequirement.REQUIRE_PRODUCT_ID);
        if (!purchase.fingerprint().equals(fingerprint(prepared))) throw rejected("PURCHASE_PRICE_OR_BASKET_CHANGED");
        return canonical(request, purchase);
    }

    public void verifyPrepared(OrderDTOs.CreateOrderRequest request, OrderItemPreparationService.PreparedOrder prepared) {
        State state = read(request.sellerId(), request.conversationId());
        Purchase purchase = requirePurchase(state, request.purchaseId(), request.purchaseFingerprint());
        if (!purchase.fingerprint().equals(fingerprint(prepared))) throw rejected("PURCHASE_PRICE_OR_BASKET_CHANGED");
    }

    public void consume(OrderDTOs.CreateOrderRequest request, OrderDTOs.OrderResponse receipt) {
        if (!request.sellerId().equals(receipt.sellerId()) || !request.conversationId().equals(receipt.conversationId()))
            throw rejected("PURCHASE_OWNER_MISMATCH");
        State state = read(request.sellerId(), request.conversationId());
        Purchase purchase = requirePurchase(state, request.purchaseId(), request.purchaseFingerprint());
        if (purchase.orderId() != null && !purchase.orderId().equals(receipt.id())) throw rejected("PURCHASE_CONSUMED");
        Purchase next = new Purchase(purchase.purchaseId(), purchase.fingerprint(), purchase.items(), purchase.subtotal(),
                purchase.discount(), purchase.total(), purchase.summary(), purchase.createdAt(), purchase.presentedAt(),
                "CONSUMED", purchase.approvalSourceMessageId(), purchase.reviewedSequence(), purchase.delivery(), receipt.id());
        write(request.sellerId(), request.conversationId(), withPurchase(state, next));
    }

    private State proof(ContextRequest request) {
        if (request.sellerId() == null || request.conversationId() == null || request.aiEpoch() == null
                || request.aiEpoch() < 0 || !StringUtils.hasText(request.sourceMessageId())) throw rejected("PURCHASE_SOURCE_REQUIRED");
        Conversation conversation = owned(request.sellerId(), request.conversationId());
        if (!List.of(MessageClassifier.AI_HANDLING, MessageClassifier.HOT_LEAD).contains(conversation.getStatus()))
            throw rejected("CHECKOUT_STATE_CHANGED");
        try {
            String raw = redis.opsForValue().get(ConversationService.whatsAppAiEpochKey(request.sellerId(), request.conversationId()));
            long current = raw == null ? 0 : Long.parseLong(raw);
            if (current != request.aiEpoch()) throw rejected("CHECKOUT_STATE_CHANGED");
        } catch (ResponseStatusException failure) { throw failure; }
        catch (RuntimeException failure) { throw rejected("PURCHASE_STATE_UNAVAILABLE"); }
        State state = read(request.sellerId(), request.conversationId());
        if (!participantHash(conversation).equals(state.participantHash()) || state.epoch() != request.aiEpoch() || state.sources().isEmpty()
                || !request.sourceMessageId().equals(latest(state).messageId())) throw rejected("PURCHASE_STALE_SOURCE");
        if (latest(state).receivedAt().isBefore(Instant.now(clock).minus(LIFETIME))) throw rejected("PURCHASE_EXPIRED");
        return state;
    }

    private Conversation owned(UUID sellerId, UUID conversationId) {
        Conversation conversation = conversations.lockBySellerIdAndId(sellerId, conversationId)
                .orElseThrow(() -> rejected("PURCHASE_OWNER_MISMATCH"));
        if (!"WHATSAPP".equals(conversation.getChannel()) || !StringUtils.hasText(conversation.getCustomerPhone()))
            throw rejected("PURCHASE_OWNER_MISMATCH");
        return conversation;
    }

    private Purchase requirePurchase(State state, UUID purchaseId, String fingerprint) {
        Purchase purchase = state.purchase();
        if (purchase == null || purchaseId == null || !purchaseId.equals(purchase.purchaseId())
                || fingerprint == null || !fingerprint.equals(purchase.fingerprint())) throw rejected("PURCHASE_PROOF_REQUIRED");
        if (!"CONSUMED".equals(purchase.status()) && purchase.createdAt().isBefore(Instant.now(clock).minus(LIFETIME)))
            throw rejected("PURCHASE_EXPIRED");
        return purchase;
    }

    private State read(UUID sellerId, UUID conversationId) {
        String json = jdbc.queryForObject("SELECT checkout_context::text FROM conversations WHERE seller_id=? AND id=?", String.class, sellerId, conversationId);
        if (json == null) return new State("WHATSAPP", null, 0, 0, null, List.of(), null);
        try {
            State state = mapper.readValue(json, State.class);
            if (!"WHATSAPP".equals(state.channel()) || state.sources() == null || state.sources().size() > SOURCE_LIMIT)
                throw rejected("PURCHASE_STATE_UNAVAILABLE");
            return state;
        } catch (ResponseStatusException failure) { throw failure; }
        catch (Exception failure) { throw rejected("PURCHASE_STATE_UNAVAILABLE"); }
    }

    private void write(UUID sellerId, UUID conversationId, State state) {
        try {
            String json = mapper.writeValueAsString(state);
            if (json.getBytes(StandardCharsets.UTF_8).length > 1048576) throw rejected("PURCHASE_STATE_LIMIT");
            jdbc.update("UPDATE conversations SET checkout_context=CAST(? AS jsonb) WHERE seller_id=? AND id=?", json, sellerId, conversationId);
        } catch (ResponseStatusException failure) { throw failure; }
        catch (Exception failure) { throw rejected("PURCHASE_STATE_UNAVAILABLE"); }
    }

    private Response response(State state, Source source, String reason, UUID sellerId, UUID conversationId) {
        Purchase purchase = state.purchase();
        if (purchase == null) return new Response("NONE", null, null, "MAD", List.of(), null, null, null,
                "0.00", null, null, source, state.sources().subList(Math.max(0, state.sources().size() - 50), state.sources().size()), null, reason, null);
        OrderDTOs.OrderResponse receipt = purchase.orderId() == null ? null
                : orders.findById(purchase.orderId())
                        .filter(order -> sellerId.equals(order.getSellerId()) && conversationId.equals(order.getConversationId()))
                        .map(order -> OrderDTOs.OrderResponse.fromEntity(order, true)).orElse(null);
        return new Response(purchase.status(), purchase.purchaseId(), purchase.fingerprint(), "MAD", purchase.items(),
                purchase.subtotal(), purchase.discount(), purchase.total(), "0.00", purchase.summary(),
                purchase.approvalSourceMessageId(), source, pending(state), purchase.delivery(), reason, receipt);
    }

    private static List<Source> pending(State state) {
        if (state.purchase() == null) return List.of();
        return state.sources().stream().filter(source -> source.sequence() > state.purchase().reviewedSequence()).toList();
    }
    private static Source latest(State state) { return state.sources().getLast(); }
    private static State withPurchase(State state, Purchase purchase) {
        return new State("WHATSAPP", state.participantHash(), state.epoch(), state.sequence(), state.latestOccurredAt(), state.sources(), purchase);
    }
    private static String trim(String value) { return StringUtils.hasText(value) ? value.trim() : null; }
    private static String money(BigDecimal value) { return value.setScale(2, java.math.RoundingMode.UNNECESSARY).toPlainString(); }
    private static boolean changed(String previous, String proposed) { return previous != null && proposed != null && !previous.equals(proposed); }
    private static boolean changedExistingDelivery(Delivery previous, Delivery proposed) {
        return previous != null && (changed(previous.deliveryName(), proposed.deliveryName())
                || changed(comparablePhone(previous.deliveryPhone()), comparablePhone(proposed.deliveryPhone()))
                || changed(previous.shippingCity(), proposed.shippingCity())
                || changed(previous.shippingAddress(), proposed.shippingAddress()));
    }
    private static String comparablePhone(String value) {
        // Treat formatting/local-prefix normalization as the same delivery field,
        // including quotes persisted before this fix. Invalid values stay distinct.
        if (value == null || !value.matches("[+0-9\\s().-]+")) return value;
        String normalized = com.smarttijara.auth.PhoneNumberUtils.normalize(value);
        return com.smarttijara.auth.PhoneNumberUtils.isValid(normalized) ? normalized : value;
    }
    private static boolean addedDelivery(Delivery previous, Delivery proposed) {
        return previous != null && (previous.deliveryName() == null && proposed.deliveryName() != null
                || previous.deliveryPhone() == null && proposed.deliveryPhone() != null
                || previous.shippingCity() == null && proposed.shippingCity() != null
                || previous.shippingAddress() == null && proposed.shippingAddress() != null);
    }
    private static Delivery mergeDelivery(Delivery previous, Delivery proposed) {
        if (previous == null) return proposed;
        return new Delivery(proposed.deliveryName() == null ? previous.deliveryName() : proposed.deliveryName(),
                proposed.deliveryPhone() == null ? previous.deliveryPhone() : proposed.deliveryPhone(),
                proposed.shippingCity() == null ? previous.shippingCity() : proposed.shippingCity(),
                proposed.shippingAddress() == null ? previous.shippingAddress() : proposed.shippingAddress());
    }
    private static List<QuoteItem> quoteItems(OrderItemPreparationService.PreparedOrder prepared) {
        return prepared.items().stream().map(item -> new QuoteItem(item.productId(), item.productName(), item.quantity(),
                money(item.catalogPrice()), money(item.agreedUnitPrice()), money(item.discountAmount()), money(item.total()))).toList();
    }
    private String fingerprint(OrderItemPreparationService.PreparedOrder prepared) {
        try {
            List<Map<String, Object>> items = prepared.items().stream()
                    .sorted(Comparator.comparing((OrderItemPreparationService.PreparedItem item) -> item.productId().toString())
                            .thenComparing(item -> money(item.agreedUnitPrice())).thenComparingInt(OrderItemPreparationService.PreparedItem::quantity))
                    .map(item -> {
                        Map<String, Object> line = new TreeMap<>();
                        line.put("productId", item.productId().toString()); line.put("quantity", item.quantity());
                        line.put("catalogUnitPrice", money(item.catalogPrice())); line.put("unitPrice", money(item.agreedUnitPrice()));
                        return line;
                    }).toList();
            Map<String, Object> commercial = new TreeMap<>();
            commercial.put("currency", "MAD"); commercial.put("items", items); commercial.put("additionalCharges", "0.00");
            commercial.put("discount", money(prepared.discount())); commercial.put("total", money(prepared.total()));
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(mapper.writeValueAsBytes(commercial)));
        } catch (Exception failure) { throw rejected("PURCHASE_INVALID_BASKET"); }
    }
    private static String summary(List<QuoteItem> items, BigDecimal discount, BigDecimal total) {
        StringBuilder text = new StringBuilder("هادي الطلبية ديالك:\n\n");
        for (QuoteItem item : items) text.append("• ").append(item.productName()).append("\n  الكمية: ").append(item.quantity())
                .append(" — الثمن للوحدة: ").append(displayAmount(new BigDecimal(item.unitPrice()))).append(" درهم\n\n");
        if (discount.signum() > 0) text.append("التخفيض: ").append(displayAmount(discount)).append(" درهم\n");
        String summary = text.append("المجموع: ").append(displayAmount(total))
                .append(" درهم\n\nواش كتأكد هاد الطلبية؟").toString();
        if (summary.getBytes(StandardCharsets.UTF_8).length > 4000
                || !summary.equals(CustomerMessageSanitizer.forCustomer(summary))) throw rejected("PURCHASE_SUMMARY_LIMIT");
        return summary;
    }
    private static String displayAmount(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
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
    private static String participantHash(Conversation conversation) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(
                    conversation.getCustomerPhone().getBytes(StandardCharsets.UTF_8)));
        } catch (Exception failure) { throw rejected("PURCHASE_OWNER_MISMATCH"); }
    }
    private static OrderDTOs.CreateOrderRequest canonical(OrderDTOs.CreateOrderRequest request, Purchase purchase) {
        List<OrderDTOs.OrderItemRequest> items = purchase.items().stream().map(item -> new OrderDTOs.OrderItemRequest(
                item.productId(), item.productName(), item.quantity(), new BigDecimal(item.unitPrice()))).toList();
        return new OrderDTOs.CreateOrderRequest(request.sellerId(), request.conversationId(), "wapp:" + purchase.purchaseId(),
                request.deliveryName(), request.deliveryPhone(), null, request.shippingCity(), request.shippingAddress(),
                null, null, null, null, items, "AI", null, request.sourceMessageId(), request.requestId(), request.aiEpoch(),
                purchase.purchaseId(), purchase.fingerprint());
    }
    private static ResponseStatusException rejected(String reason) { return new ResponseStatusException(HttpStatus.CONFLICT, reason); }
}
