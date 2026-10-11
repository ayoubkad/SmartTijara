package com.smarttijara.order;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.auth.PhoneNumberUtils;
import com.smarttijara.common.PhoneNormalizer;
import com.smarttijara.product.ProductRepository;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
@RequiredArgsConstructor
public class OrderAmendmentService {
    private final OrderRepository orders;
    private final ProductRepository products;
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final OrderService events;

    public record Result(OrderDTOs.OrderResponse order, boolean duplicate, boolean amended) {}

    @Transactional
    public Result amend(AmendOrderRequest req) {
        if (req.sellerId() == null || req.conversationId() == null || req.messageId() == null
                || req.messageId().isBlank() || req.messageId().length() > 255) {
            throw new IllegalArgumentException("sellerId, conversationId and stable messageId are required");
        }
        Map<String, String> patch = new TreeMap<>();
        field(patch, "deliveryName", req.deliveryName(), 150);
        field(patch, "deliveryPhone", req.deliveryPhone(), 30);
        field(patch, "shippingCity", req.shippingCity(), 100);
        field(patch, "shippingAddress", req.shippingAddress(), 1000);
        if (patch.containsKey("deliveryPhone")) {
            patch.put("deliveryPhone", PhoneNormalizer.normalizeMoroccan(patch.get("deliveryPhone")));
        }
        // Canonical request state is independent of the mutable current order.
        SortedMap<String, Integer> desired = null;
        if (req.desiredItems() != null) {
            if (!req.desiredItems().isArray()) throw new IllegalArgumentException("desiredItems must be an array");
            if (req.desiredItems().isEmpty()) throw error(OrderDTOs.OrderErrorCode.EMPTY_CART_NOT_ALLOWED);
            desired = new TreeMap<>();
            for (JsonNode item : req.desiredItems()) {
                UUID id = UUID.fromString(item.path("productId").asText());
                JsonNode qty = item.path("quantity");
                if (!qty.isIntegralNumber() || !qty.canConvertToInt() || qty.intValue() < 1 || qty.intValue() > 99)
                    throw new IllegalArgumentException("quantity must be between 1 and 99");
                int total = desired.merge(id.toString(), qty.intValue(), Integer::sum);
                if (total > 99) throw new IllegalArgumentException("combined quantity must not exceed 99");
            }
        }
        if (desired == null && patch.isEmpty()) throw error(OrderDTOs.OrderErrorCode.NO_CHANGES_REQUESTED);

        UUID target;
        if (req.orderNumber() != null) {
            String number = req.orderNumber().replaceFirst("^CMD-", "");
            target = orders.findTargetId(req.sellerId(), req.conversationId(), Long.valueOf(number))
                    .orElseThrow(() -> error(OrderDTOs.OrderErrorCode.NO_AMENDABLE_ORDER));
        } else {
            List<UUID> ids = orders.findConfirmedIds(req.sellerId(), req.conversationId());
            if (ids.isEmpty()) throw error(OrderDTOs.OrderErrorCode.NO_AMENDABLE_ORDER);
            if (ids.size() != 1) throw error(OrderDTOs.OrderErrorCode.AMBIGUOUS_TARGET_ORDER);
            target = ids.iterator().next();
        }
        // No entity/items were loaded by target resolution. This SELECT FOR UPDATE is the correctness boundary.
        Order order = orders.lockBySellerIdAndId(req.sellerId(), target)
                .orElseThrow(() -> error(OrderDTOs.OrderErrorCode.NO_AMENDABLE_ORDER));
        if (!req.conversationId().equals(order.getConversationId())) throw error(OrderDTOs.OrderErrorCode.NO_AMENDABLE_ORDER);
        validateInstagramDeliveryPhone(req, patch);
        String key = hash(Arrays.asList(req.sellerId().toString(), target.toString(), req.messageId(),
                desired == null ? "PRESERVE_CART" : desired, patch));
        if (Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM order_amendments WHERE seller_id=? AND order_id=? AND amendment_key=?)",
                Boolean.class, req.sellerId(), target, key))) {
            return new Result(OrderDTOs.OrderResponse.fromEntity(order, true), true, false);
        }
        if (order.getStatus() != OrderStatus.CONFIRMED) throw error(OrderDTOs.OrderErrorCode.ORDER_NOT_AMENDABLE);

        List<OrderItem> finalItems = new ArrayList<>(order.getItems());
        SortedMap<String, Integer> current = new TreeMap<>();
        Map<String, OrderItem> existing = new HashMap<>();
        for (OrderItem item : order.getItems()) {
            if (item.getProductId() != null) {
                String id = item.getProductId().toString();
                current.merge(id, item.getQuantity(), Integer::sum);
                existing.putIfAbsent(id, item);
            } else if (desired != null) {
                throw new IllegalArgumentException("Cart containing an unavailable product requires merchant review");
            }
        }
        List<Map<String, Object>> itemDiff = new ArrayList<>();
        SortedMap<String, Integer> deltas = new TreeMap<>();
        if (desired != null) {
            finalItems = new ArrayList<>();
            SortedSet<String> union = new TreeSet<>(current.keySet());
            union.addAll(desired.keySet());
            for (String id : union) {
                int before = current.getOrDefault(id, 0), after = desired.getOrDefault(id, 0);
                if (after != before) {
                    deltas.put(id, after - before);
                    itemDiff.add(Map.of("productId", id, "before", before, "after", after));
                }
                if (after == 0) continue;
                OrderItem old = existing.get(id);
                OrderItem item = new OrderItem();
                item.setProductId(UUID.fromString(id));
                if (old != null) {
                    // Preserve every persisted price tranche when creation contained duplicate product IDs.
                    List<OrderItem> oldLines = order.getItems().stream().filter(i -> UUID.fromString(id).equals(i.getProductId())).toList();
                    int remaining = after;
                    for (int index = 0; index < oldLines.size() && remaining > 0; index++) {
                        OrderItem line = oldLines.get(index);
                        int quantity = index == oldLines.size() - 1 ? remaining : Math.min(remaining, line.getQuantity());
                        OrderItem copy = pricedItem(line.getProductId(), line.getProductName(), line.getUnitPrice(), line.getAgreedUnitPrice(), quantity);
                        finalItems.add(copy);
                        remaining -= quantity;
                    }
                    continue;
                } else {
                    var product = products.findBySellerIdAndId(req.sellerId(), UUID.fromString(id))
                            .orElseThrow(() -> new UncatalogedItemException("Product not in seller catalog", id));
                    // New amendment products use catalog price; negotiated price input is never accepted.
                    item.setProductName(product.getName());
                    item.setUnitPrice(product.getPrice());
                    item.setAgreedUnitPrice(product.getPrice());
                }
                finalItems.add(pricedItem(item.getProductId(), item.getProductName(), item.getUnitPrice(), item.getAgreedUnitPrice(), after));
            }
        }
        BigDecimal subtotal = BigDecimal.ZERO, discount = BigDecimal.ZERO, total = BigDecimal.ZERO;
        for (OrderItem item : finalItems) {
            subtotal = subtotal.add(item.getUnitPrice().multiply(BigDecimal.valueOf(item.getQuantity())));
            discount = discount.add(item.getDiscountAmount());
            total = total.add(item.getSubtotal());
        }
        Map<String, Object> deliveryDiff = new TreeMap<>();
        Map<String, String> oldDelivery = Map.of("deliveryName", order.getDeliveryName(), "deliveryPhone", order.getDeliveryPhone(),
                "shippingCity", order.getShippingCity(), "shippingAddress", order.getShippingAddress());
        patch.forEach((field, value) -> {
            if (!value.equals(oldDelivery.get(field))) deliveryDiff.put(field, Map.of("before", oldDelivery.get(field), "after", value));
        });
        long previousVersion = order.getVersion();
        // Immutable, complete audit/reservation inserted before any stock or item effects; rollback removes it too.
        int inserted = jdbc.update("""
                INSERT INTO order_amendments(id,seller_id,order_id,amendment_key,message_id,previous_order_version,
                    resulting_order_version,items_diff,delivery_diff,previous_total,new_total)
                VALUES (?,?,?,?,?,?,?,CAST(? AS jsonb),CAST(? AS jsonb),?,?)
                ON CONFLICT (seller_id,order_id,amendment_key) DO NOTHING
                """, UUID.randomUUID(), req.sellerId(), target, key, req.messageId(), previousVersion,
                previousVersion + 1, json(itemDiff), json(deliveryDiff), order.getTotalAmount(), total);
        if (inserted == 0) return new Result(OrderDTOs.OrderResponse.fromEntity(order, true), true, false);
        Instant now = Instant.now();
        for (var entry : deltas.entrySet()) {
            UUID id = UUID.fromString(entry.getKey());
            int delta = entry.getValue();
            if (delta > 0 && products.decrementStockAtomically(id, req.sellerId(), delta, now) == 0)
                throw new InsufficientStockException("Insufficient stock", entry.getKey(), 0);
            if (delta < 0) products.restockAtomically(id, req.sellerId(), -delta, now);
        }
        if (desired != null) {
            order.getItems().clear();
            finalItems.forEach(order::addItem);
        }
        if (patch.containsKey("deliveryName")) order.setDeliveryName(patch.get("deliveryName"));
        if (patch.containsKey("deliveryPhone")) order.setDeliveryPhone(patch.get("deliveryPhone"));
        if (patch.containsKey("shippingCity")) order.setShippingCity(patch.get("shippingCity"));
        if (patch.containsKey("shippingAddress")) order.setShippingAddress(patch.get("shippingAddress"));
        order.setSubtotalAmount(subtotal);
        order.setDiscountAmount(discount);
        order.setTotalAmount(total);
        order.setUpdatedAt(now);
        orders.flush();
        if (order.getVersion() != previousVersion + 1) throw new IllegalStateException("Unexpected amendment version");
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() {
                events.evictDashboardCache(req.sellerId());
                events.publishOrderEvent(order, "order.updated");
            }
        });
        return new Result(OrderDTOs.OrderResponse.fromEntity(order, false), false, true);
    }

    private void validateInstagramDeliveryPhone(AmendOrderRequest req, Map<String, String> patch) {
        if (!patch.containsKey("deliveryPhone")) return;
        // Apply the existing checkout identity rule to delivery-contact changes too.
        // The scoped participant ID remains routing data, never a delivery phone.
        List<String> participants = jdbc.query("""
                SELECT provider_external_id FROM conversations
                WHERE id = ? AND seller_id = ? AND channel = 'INSTAGRAM'
                """, (rs, index) -> rs.getString("provider_external_id"), req.conversationId(), req.sellerId());
        if (!participants.isEmpty()) {
            String phone = patch.get("deliveryPhone");
            if (!PhoneNumberUtils.isValid(phone) || phone.equals(PhoneNumberUtils.normalize(participants.get(0)))) {
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.BAD_REQUEST, "INSTAGRAM_CHECKOUT_PHONE_REQUIRED");
            }
        }
    }

    private static OrderItem pricedItem(UUID id, String name, BigDecimal catalog, BigDecimal agreed, int quantity) {
        OrderItem item = new OrderItem();
        item.setProductId(id); item.setProductName(name); item.setUnitPrice(catalog); item.setAgreedUnitPrice(agreed);
        item.setQuantity(quantity); item.setDiscountAmount(catalog.subtract(agreed).multiply(BigDecimal.valueOf(quantity)));
        item.setSubtotal(agreed.multiply(BigDecimal.valueOf(quantity))); item.setCatalogMatched(true);
        return item;
    }

    private void field(Map<String, String> patch, String name, JsonNode value, int max) {
        if (value == null) return;
        if (!value.isTextual() || value.asText().isBlank() || value.asText().length() > max)
            throw new IllegalArgumentException(name + " must be a non-empty string of at most " + max + " characters");
        patch.put(name, value.asText());
    }
    private String json(Object value) {
        try { return mapper.writeValueAsString(value); }
        catch (Exception e) { throw new IllegalArgumentException("Cannot serialize amendment", e); }
    }
    private String hash(Object value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(json(value).getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    private static OrderServiceException error(OrderDTOs.OrderErrorCode code) { return new OrderServiceException(code, code.name()); }
}
