package com.smarttijara.order;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.product.ProductRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class OrderAmendmentService {
    private final OrderRepository orders;
    private final ProductRepository products;
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final OrderService events;

    public record Result(OrderDTOs.OrderResponse order, boolean duplicate, boolean amended) {}

    private record AmendmentSpec(OrderDeliveryPatcher.DeliveryPatch patch, SortedMap<String, Integer> desired) {}

    private record AmendmentContext(
            AmendOrderRequest req,
            UUID targetId,
            Order order,
            OrderDeliveryPatcher.DeliveryPatch patch,
            SortedMap<String, Integer> desired,
            String amendmentKey
    ) {}

    @Transactional
    public Result amend(AmendOrderRequest req) {
        AmendmentSpec spec = parseAndValidateSpec(req);
        UUID targetId = resolveTargetOrderId(req);
        // No entity/items were loaded by target resolution. This SELECT FOR UPDATE is the correctness boundary.
        Order order = lockOwnedOrder(req, targetId);
        OrderDeliveryPatcher.validateInstagramDeliveryPhone(jdbc, req, spec.patch());
        String key = hash(Arrays.asList(req.sellerId().toString(), targetId.toString(), req.messageId(),
                spec.desired() == null ? "PRESERVE_CART" : spec.desired(), spec.patch().fields()));
        var ctx = new AmendmentContext(req, targetId, order, spec.patch(), spec.desired(), key);
        if (amendmentAlreadyRecorded(ctx)) {
            return new Result(OrderDTOs.OrderResponse.fromEntity(order, true), true, false);
        }
        if (order.getStatus() != OrderStatus.CONFIRMED) {
            throw error(OrderDTOs.OrderErrorCode.ORDER_NOT_AMENDABLE);
        }
        return commitAmendment(ctx);
    }

    private Result commitAmendment(AmendmentContext ctx) {
        var plan = OrderLineAmendmentApplier.planAmendment(
                new OrderLineAmendmentApplier.AmendmentPlanInput(
                        products, ctx.order(), ctx.req().sellerId(), ctx.desired()));
        Map<String, Object> deliveryDiff = OrderDeliveryPatcher.computeDiff(ctx.order(), ctx.patch());
        if (insertAmendmentRecord(ctx, plan, deliveryDiff) == 0) {
            return new Result(OrderDTOs.OrderResponse.fromEntity(ctx.order(), true), true, false);
        }
        applyCommittedAmendment(ctx, plan);
        return new Result(OrderDTOs.OrderResponse.fromEntity(ctx.order(), false), false, true);
    }

    private static AmendmentSpec parseAndValidateSpec(AmendOrderRequest req) {
        validateRequest(req);
        OrderDeliveryPatcher.DeliveryPatch patch = OrderDeliveryPatcher.extractPatch(req);
        // Canonical request state is independent of the mutable current order.
        SortedMap<String, Integer> desired = OrderLineAmendmentApplier.parseDesiredItems(req);
        if (desired == null && patch.isEmpty()) {
            throw error(OrderDTOs.OrderErrorCode.NO_CHANGES_REQUESTED);
        }
        return new AmendmentSpec(patch, desired);
    }

    private static void validateRequest(AmendOrderRequest req) {
        if (req.sellerId() == null || req.conversationId() == null) {
            throw new IllegalArgumentException("sellerId, conversationId and stable messageId are required");
        }
        if (!isValidMessageId(req.messageId())) {
            throw new IllegalArgumentException("sellerId, conversationId and stable messageId are required");
        }
    }

    private static boolean isValidMessageId(String messageId) {
        return messageId != null && !messageId.isBlank() && messageId.length() <= 255;
    }

    private UUID resolveTargetOrderId(AmendOrderRequest req) {
        if (req.orderNumber() != null) {
            String number = req.orderNumber().replaceFirst("^CMD-", "");
            return orders.findTargetId(req.sellerId(), req.conversationId(), Long.valueOf(number))
                    .orElseThrow(() -> error(OrderDTOs.OrderErrorCode.NO_AMENDABLE_ORDER));
        }
        List<UUID> ids = orders.findConfirmedIds(req.sellerId(), req.conversationId());
        if (ids.isEmpty()) throw error(OrderDTOs.OrderErrorCode.NO_AMENDABLE_ORDER);
        if (ids.size() != 1) throw error(OrderDTOs.OrderErrorCode.AMBIGUOUS_TARGET_ORDER);
        return ids.iterator().next();
    }

    private Order lockOwnedOrder(AmendOrderRequest req, UUID targetId) {
        Order order = orders.lockBySellerIdAndId(req.sellerId(), targetId)
                .orElseThrow(() -> error(OrderDTOs.OrderErrorCode.NO_AMENDABLE_ORDER));
        if (!req.conversationId().equals(order.getConversationId())) {
            throw error(OrderDTOs.OrderErrorCode.NO_AMENDABLE_ORDER);
        }
        return order;
    }

    private boolean amendmentAlreadyRecorded(AmendmentContext ctx) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM order_amendments WHERE seller_id=? AND order_id=? AND amendment_key=?)",
                Boolean.class, ctx.req().sellerId(), ctx.targetId(), ctx.amendmentKey()));
    }

    private int insertAmendmentRecord(
            AmendmentContext ctx,
            OrderLineAmendmentApplier.LineAmendmentPlan plan,
            Map<String, Object> deliveryDiff) {
        long previousVersion = ctx.order().getVersion();
        // Immutable, complete audit/reservation inserted before any stock or item effects; rollback removes it too.
        return jdbc.update("""
                INSERT INTO order_amendments(id,seller_id,order_id,amendment_key,message_id,previous_order_version,
                    resulting_order_version,items_diff,delivery_diff,previous_total,new_total)
                VALUES (?,?,?,?,?,?,?,CAST(? AS jsonb),CAST(? AS jsonb),?,?)
                ON CONFLICT (seller_id,order_id,amendment_key) DO NOTHING
                """, UUID.randomUUID(), ctx.req().sellerId(), ctx.targetId(), ctx.amendmentKey(),
                ctx.req().messageId(), previousVersion, previousVersion + 1,
                json(plan.itemDiff()), json(deliveryDiff), ctx.order().getTotalAmount(), plan.totals().total());
    }

    private void applyCommittedAmendment(AmendmentContext ctx, OrderLineAmendmentApplier.LineAmendmentPlan plan) {
        Order order = ctx.order();
        long previousVersion = order.getVersion();
        Instant now = Instant.now();
        OrderLineAmendmentApplier.applyStockAndItems(
                new OrderLineAmendmentApplier.StockApplyInput(products, ctx.req().sellerId(), plan.deltas(), now),
                order, plan, ctx.desired() != null);
        OrderDeliveryPatcher.applyPatch(order, ctx.patch());
        order.setSubtotalAmount(plan.totals().subtotal());
        order.setDiscountAmount(plan.totals().discount());
        order.setTotalAmount(plan.totals().total());
        order.setUpdatedAt(now);
        orders.flush();
        if (order.getVersion() != previousVersion + 1) {
            throw new IllegalStateException("Unexpected amendment version");
        }
        UUID sellerId = ctx.req().sellerId();
        events.runAfterCommit(() -> {
            events.evictDashboardCache(sellerId);
            events.publishOrderEvent(order, "order.updated");
        });
    }

    private String json(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalArgumentException("Cannot serialize amendment", e);
        }
    }

    private String hash(Object value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(json(value).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static OrderServiceException error(OrderDTOs.OrderErrorCode code) {
        return new OrderServiceException(code, code.name());
    }
}
