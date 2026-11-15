package com.smarttijara.order;

import com.fasterxml.jackson.databind.JsonNode;
import com.smarttijara.product.ProductRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

final class OrderLineAmendmentApplier {
    private OrderLineAmendmentApplier() {}

    record OrderTotals(BigDecimal subtotal, BigDecimal discount, BigDecimal total) {}

    record LineAmendmentPlan(
            List<OrderItem> finalItems,
            List<Map<String, Object>> itemDiff,
            SortedMap<String, Integer> deltas,
            OrderTotals totals
    ) {}

    record AmendmentPlanInput(ProductRepository products, Order order, UUID sellerId, SortedMap<String, Integer> desired) {}

    record StockApplyInput(ProductRepository products, UUID sellerId, SortedMap<String, Integer> deltas, Instant now) {}

    private record CurrentCartState(SortedMap<String, Integer> quantities, Map<String, OrderItem> existingByProductId) {}

    private record PricedItemSpec(UUID id, String name, BigDecimal catalog, BigDecimal agreed, int quantity) {}

    private record ProductBuildContext(
            AmendmentPlanInput input,
            CurrentCartState current,
            List<OrderItem> finalItems,
            List<Map<String, Object>> itemDiff,
            SortedMap<String, Integer> deltas
    ) {}

    static SortedMap<String, Integer> parseDesiredItems(AmendOrderRequest req) {
        if (req.desiredItems() == null) return null;
        if (!req.desiredItems().isArray()) {
            throw new IllegalArgumentException("desiredItems must be an array");
        }
        if (req.desiredItems().isEmpty()) {
            throw OrderAmendmentService.error(OrderDTOs.OrderErrorCode.EMPTY_CART_NOT_ALLOWED);
        }
        SortedMap<String, Integer> desired = new TreeMap<>();
        for (JsonNode item : req.desiredItems()) {
            accumulateDesiredItem(desired, item);
        }
        return desired;
    }

    private static void accumulateDesiredItem(SortedMap<String, Integer> desired, JsonNode item) {
        UUID id = UUID.fromString(item.path("productId").asText());
        JsonNode qty = item.path("quantity");
        if (!isValidItemQuantity(qty)) {
            throw new IllegalArgumentException("quantity must be between 1 and 99");
        }
        int total = desired.merge(id.toString(), qty.intValue(), Integer::sum);
        if (total > 99) {
            throw new IllegalArgumentException("combined quantity must not exceed 99");
        }
    }

    private static boolean isValidItemQuantity(JsonNode qty) {
        if (!qty.isIntegralNumber() || !qty.canConvertToInt()) return false;
        int value = qty.intValue();
        return value >= 1 && value <= 99;
    }

    static LineAmendmentPlan planAmendment(AmendmentPlanInput input) {
        CurrentCartState current = indexCurrentItems(input.order(), input.desired() != null);
        List<OrderItem> finalItems = new ArrayList<>(input.order().getItems());
        List<Map<String, Object>> itemDiff = new ArrayList<>();
        SortedMap<String, Integer> deltas = new TreeMap<>();
        if (input.desired() != null) {
            finalItems = rebuildDesiredItems(new ProductBuildContext(
                    input, current, new ArrayList<>(), itemDiff, deltas));
        }
        return new LineAmendmentPlan(finalItems, itemDiff, deltas, calculateTotals(finalItems));
    }

    private static CurrentCartState indexCurrentItems(Order order, boolean amendingItems) {
        SortedMap<String, Integer> current = new TreeMap<>();
        Map<String, OrderItem> existing = new HashMap<>();
        for (OrderItem item : order.getItems()) {
            if (item.getProductId() != null) {
                String id = item.getProductId().toString();
                current.merge(id, item.getQuantity(), Integer::sum);
                existing.putIfAbsent(id, item);
            } else if (amendingItems) {
                throw new IllegalArgumentException("Cart containing an unavailable product requires merchant review");
            }
        }
        return new CurrentCartState(current, existing);
    }

    private static List<OrderItem> rebuildDesiredItems(ProductBuildContext ctx) {
        SortedSet<String> union = new TreeSet<>(ctx.current().quantities().keySet());
        union.addAll(ctx.input().desired().keySet());
        for (String productIdText : union) {
            applyProductLineChange(ctx, UUID.fromString(productIdText));
        }
        return ctx.finalItems();
    }

    private static void applyProductLineChange(ProductBuildContext ctx, UUID productId) {
        String key = productId.toString();
        int before = ctx.current().quantities().getOrDefault(key, 0);
        int after = ctx.input().desired().getOrDefault(key, 0);
        if (after != before) {
            ctx.deltas().put(key, after - before);
            ctx.itemDiff().add(Map.of("productId", key, "before", before, "after", after));
        }
        if (after == 0) return;
        OrderItem old = ctx.current().existingByProductId().get(key);
        if (old != null) {
            appendPreservedPriceTranches(ctx.input().order(), ctx.finalItems(), productId, after);
            return;
        }
        ctx.finalItems().add(buildCatalogPricedItem(ctx.input(), productId, after));
    }

    private static void appendPreservedPriceTranches(
            Order order, List<OrderItem> finalItems, UUID productId, int desiredQuantity) {
        // Preserve every persisted price tranche when creation contained duplicate product IDs.
        List<OrderItem> oldLines = order.getItems().stream()
                .filter(i -> productId.equals(i.getProductId()))
                .toList();
        int remaining = desiredQuantity;
        for (int index = 0; index < oldLines.size() && remaining > 0; index++) {
            OrderItem line = oldLines.get(index);
            int quantity = index == oldLines.size() - 1 ? remaining : Math.min(remaining, line.getQuantity());
            finalItems.add(pricedItem(new PricedItemSpec(
                    line.getProductId(), line.getProductName(),
                    line.getUnitPrice(), line.getAgreedUnitPrice(), quantity)));
            remaining -= quantity;
        }
    }

    private static OrderItem buildCatalogPricedItem(AmendmentPlanInput input, UUID productId, int quantity) {
        String key = productId.toString();
        var product = input.products().findBySellerIdAndId(input.sellerId(), productId)
                .orElseThrow(() -> new UncatalogedItemException("Product not in seller catalog", key));
        // New amendment products use catalog price; negotiated price input is never accepted.
        return pricedItem(new PricedItemSpec(
                productId, product.getName(), product.getPrice(), product.getPrice(), quantity));
    }

    private static OrderTotals calculateTotals(List<OrderItem> items) {
        BigDecimal subtotal = BigDecimal.ZERO;
        BigDecimal discount = BigDecimal.ZERO;
        BigDecimal total = BigDecimal.ZERO;
        for (OrderItem item : items) {
            subtotal = subtotal.add(item.getUnitPrice().multiply(BigDecimal.valueOf(item.getQuantity())));
            discount = discount.add(item.getDiscountAmount());
            total = total.add(item.getSubtotal());
        }
        return new OrderTotals(subtotal, discount, total);
    }

    static void applyStockAndItems(StockApplyInput stockInput, Order order, LineAmendmentPlan plan, boolean replaceItems) {
        for (var entry : plan.deltas().entrySet()) {
            UUID id = UUID.fromString(entry.getKey());
            int delta = entry.getValue();
            if (delta > 0 && stockInput.products().decrementStockAtomically(
                    id, stockInput.sellerId(), delta, stockInput.now()) == 0) {
                throw new InsufficientStockException("Insufficient stock", entry.getKey(), 0);
            }
            if (delta < 0) {
                stockInput.products().restockAtomically(id, stockInput.sellerId(), -delta, stockInput.now());
            }
        }
        if (replaceItems) {
            order.getItems().clear();
            plan.finalItems().forEach(order::addItem);
        }
    }

    private static OrderItem pricedItem(PricedItemSpec spec) {
        OrderItem item = new OrderItem();
        item.setProductId(spec.id());
        item.setProductName(spec.name());
        item.setUnitPrice(spec.catalog());
        item.setAgreedUnitPrice(spec.agreed());
        item.setQuantity(spec.quantity());
        item.setDiscountAmount(spec.catalog().subtract(spec.agreed()).multiply(BigDecimal.valueOf(spec.quantity())));
        item.setSubtotal(spec.agreed().multiply(BigDecimal.valueOf(spec.quantity())));
        item.setCatalogMatched(true);
        return item;
    }
}
