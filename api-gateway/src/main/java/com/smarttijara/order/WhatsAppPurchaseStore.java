package com.smarttijara.order;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.conversation.Conversation;
import com.smarttijara.conversation.ConversationRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

final class WhatsAppPurchaseStore {
    static final int SOURCE_LIMIT = 200;

    private final JdbcTemplate jdbc;
    private final ConversationRepository conversations;
    private final OrderRepository orders;
    private final ObjectMapper mapper;
    private final Clock clock;

    WhatsAppPurchaseStore(JdbcTemplate jdbc, ConversationRepository conversations,
                          OrderRepository orders, ObjectMapper mapper, Clock clock) {
        this.jdbc = jdbc;
        this.conversations = conversations;
        this.orders = orders;
        this.mapper = mapper;
        this.clock = clock;
    }

    Conversation owned(UUID sellerId, UUID conversationId) {
        Conversation conversation = conversations.lockBySellerIdAndId(sellerId, conversationId)
                .orElseThrow(() -> rejected("PURCHASE_OWNER_MISMATCH"));
        if (!"WHATSAPP".equals(conversation.getChannel()) || !StringUtils.hasText(conversation.getCustomerPhone())) {
            throw rejected("PURCHASE_OWNER_MISMATCH");
        }
        return conversation;
    }

    boolean isExpiredUnconsumedPurchase(WhatsAppPurchaseService.Purchase purchase) {
        if (purchase == null || "CONSUMED".equals(purchase.status())) return false;
        return !purchase.createdAt().isAfter(Instant.now(clock).minus(WhatsAppQuoteEvaluator.LIFETIME));
    }

    WhatsAppPurchaseService.Purchase requirePurchase(WhatsAppPurchaseService.State state,
                                                     UUID purchaseId, String fingerprint) {
        WhatsAppPurchaseService.Purchase purchase = state.purchase();
        if (!matchesPurchaseProof(purchase, purchaseId, fingerprint)) {
            throw rejected("PURCHASE_PROOF_REQUIRED");
        }
        if (isExpiredUnconsumedPurchase(purchase)) {
            throw rejected("PURCHASE_EXPIRED");
        }
        return purchase;
    }

    private static boolean matchesPurchaseProof(WhatsAppPurchaseService.Purchase purchase,
                                                UUID purchaseId, String fingerprint) {
        if (purchase == null || purchaseId == null) return false;
        if (!purchaseId.equals(purchase.purchaseId())) return false;
        return fingerprint != null && fingerprint.equals(purchase.fingerprint());
    }

    WhatsAppPurchaseService.State read(UUID sellerId, UUID conversationId) {
        String json = jdbc.queryForObject(
                "SELECT checkout_context::text FROM conversations WHERE seller_id=? AND id=?",
                String.class, sellerId, conversationId);
        if (json == null) return new WhatsAppPurchaseService.State("WHATSAPP", null, 0, 0, null, List.of(), null);
        return parseStateJson(json);
    }

    private WhatsAppPurchaseService.State parseStateJson(String json) {
        try {
            WhatsAppPurchaseService.State state = mapper.readValue(json, WhatsAppPurchaseService.State.class);
            if (!isValidPersistedState(state)) throw rejected("PURCHASE_STATE_UNAVAILABLE");
            return state;
        } catch (ResponseStatusException failure) {
            throw failure;
        } catch (Exception failure) {
            throw rejected("PURCHASE_STATE_UNAVAILABLE");
        }
    }

    private static boolean isValidPersistedState(WhatsAppPurchaseService.State state) {
        if (!"WHATSAPP".equals(state.channel()) || state.sources() == null) return false;
        return state.sources().size() <= SOURCE_LIMIT;
    }

    void write(UUID sellerId, UUID conversationId, WhatsAppPurchaseService.State state) {
        try {
            String json = mapper.writeValueAsString(state);
            if (json.getBytes(StandardCharsets.UTF_8).length > 1048576) throw rejected("PURCHASE_STATE_LIMIT");
            jdbc.update("UPDATE conversations SET checkout_context=CAST(? AS jsonb) WHERE seller_id=? AND id=?",
                    json, sellerId, conversationId);
        } catch (ResponseStatusException failure) {
            throw failure;
        } catch (Exception failure) {
            throw rejected("PURCHASE_STATE_UNAVAILABLE");
        }
    }

    boolean hasConsumedOrder(UUID sellerId, UUID conversationId, WhatsAppPurchaseService.Purchase purchase) {
        return orders.findBySellerIdAndIdempotencyKey(sellerId, "wapp:" + purchase.purchaseId())
                .filter(order -> purchase.orderId().equals(order.getId()) && conversationId.equals(order.getConversationId()))
                .isPresent();
    }

    WhatsAppPurchaseService.Response buildResponse(WhatsAppPurchaseAuthorizer.PurchaseResponseContext ctx) {
        return buildResponse(orders, ctx);
    }

    static WhatsAppPurchaseService.Response buildResponse(OrderRepository orders,
                                                          WhatsAppPurchaseAuthorizer.PurchaseResponseContext ctx) {
        WhatsAppPurchaseService.Purchase purchase = ctx.state().purchase();
        if (purchase == null) {
            int size = ctx.state().sources().size();
            List<WhatsAppPurchaseService.Source> recent = ctx.state().sources().subList(Math.max(0, size - 50), size);
            return new WhatsAppPurchaseService.Response("NONE", null, null, "MAD", List.of(), null, null, null,
                    "0.00", null, null, ctx.source(), recent, null, ctx.reason(), null);
        }
        OrderDTOs.OrderResponse receipt = resolveReceipt(orders, purchase, ctx.sellerId(), ctx.conversationId());
        return new WhatsAppPurchaseService.Response(
                purchase.status(), purchase.purchaseId(), purchase.fingerprint(), "MAD", purchase.items(),
                purchase.subtotal(), purchase.discount(), purchase.total(), "0.00", purchase.summary(),
                purchase.approvalSourceMessageId(), ctx.source(), pending(ctx.state()), purchase.delivery(),
                ctx.reason(), receipt);
    }

    private static OrderDTOs.OrderResponse resolveReceipt(
            OrderRepository orders, WhatsAppPurchaseService.Purchase purchase, UUID sellerId, UUID conversationId) {
        if (purchase.orderId() == null) return null;
        return orders.findById(purchase.orderId())
                .filter(order -> sellerId.equals(order.getSellerId()) && conversationId.equals(order.getConversationId()))
                .map(order -> OrderDTOs.OrderResponse.fromEntity(order, true))
                .orElse(null);
    }

    static List<WhatsAppPurchaseService.Source> pending(WhatsAppPurchaseService.State state) {
        if (state.purchase() == null) return List.of();
        return state.sources().stream()
                .filter(source -> source.sequence() > state.purchase().reviewedSequence())
                .toList();
    }

    static WhatsAppPurchaseService.Source latest(WhatsAppPurchaseService.State state) {
        return state.sources().getLast();
    }

    static WhatsAppPurchaseService.State withPurchase(WhatsAppPurchaseService.State state,
                                                      WhatsAppPurchaseService.Purchase purchase) {
        return new WhatsAppPurchaseService.State(
                "WHATSAPP", state.participantHash(), state.epoch(), state.sequence(),
                state.latestOccurredAt(), state.sources(), purchase);
    }

    static String participantHash(Conversation conversation) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(
                    conversation.getCustomerPhone().getBytes(StandardCharsets.UTF_8)));
        } catch (Exception failure) {
            throw rejected("PURCHASE_OWNER_MISMATCH");
        }
    }

    static ResponseStatusException rejected(String reason) {
        return new ResponseStatusException(HttpStatus.CONFLICT, reason);
    }
}
