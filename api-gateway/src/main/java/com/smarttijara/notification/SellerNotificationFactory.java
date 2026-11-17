package com.smarttijara.notification;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.notification.SellerNotificationDTOs.LowStockAlert;
import com.smarttijara.notification.SellerNotificationDTOs.NotificationSummary;
import com.smarttijara.notification.SellerNotificationDTOs.UrgentEscalationAlert;
import com.smarttijara.order.Order;
import com.smarttijara.order.OrderItem;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.util.StringUtils;

/** Pure factory and formatting helpers for persistent seller notifications. */
final class SellerNotificationFactory {

    private static final int MAX_TITLE_LENGTH = 180;
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private record TextSlice(String raw, int limit) {}

    private record ChannelFallback(String channel, String fallback) {}

    private record NotificationSeed(
            UUID sellerId,
            SellerNotificationType type,
            String title,
            String body,
            String referenceId,
            String channel,
            Map<String, Object> metadata) {}

    private record OrderSnapshot(
            Order order,
            String orderCode,
            String customerName,
            String itemSummary,
            int totalQty) {}

    private SellerNotificationFactory() {
    }

    static SellerNotification forOrderConfirmed(Order order, String channel, ObjectMapper mapper) {
        var snapshot = new OrderSnapshot(
                order,
                "#" + order.formattedOrderNumber(),
                sanitize(new TextSlice(order.getDeliveryName(), 80)),
                buildItemSummary(order.getItems()),
                countTotalQuantity(order.getItems()));
        NotificationSeed seed = new NotificationSeed(
                order.getSellerId(),
                SellerNotificationType.ORDER_CONFIRMED,
                sanitize(new TextSlice("طلبية مؤكدة " + snapshot.orderCode(), MAX_TITLE_LENGTH)),
                joinNonBlank(List.of(snapshot.customerName(), snapshot.itemSummary(), formatMoney(order))),
                order.getId().toString(),
                resolveChannel(new ChannelFallback(channel, "SYSTEM")),
                buildOrderMetadata(snapshot));
        return materialize(seed, mapper);
    }

    static SellerNotification forUrgentEscalation(UrgentEscalationAlert alert, ObjectMapper mapper) {
        String channel = resolveChannel(new ChannelFallback(alert.channel(), "WHATSAPP"));
        String title = escalationTitle(alert);
        String cleanReason = sanitize(new TextSlice(alert.reason(), 160));
        String body = joinNonBlank(List.of(
                resolveCustomerLabel(alert),
                StringUtils.hasText(cleanReason) ? cleanReason : title));
        NotificationSeed seed = new NotificationSeed(
                alert.sellerId(),
                SellerNotificationType.URGENT_ESCALATION,
                title,
                body,
                alert.conversationId() != null ? alert.conversationId().toString() : null,
                channel,
                buildEscalationMetadata(alert, channel, cleanReason));
        return materialize(seed, mapper);
    }

    static SellerNotification forLowStock(LowStockAlert alert, ObjectMapper mapper) {
        String safeName = sanitize(new TextSlice(alert.productName(), 80));
        boolean outOfStock = alert.remainingStock() <= 0;
        String titlePrefix = outOfStock ? "نفاد المخزون: " : "مخزون منخفض: ";
        String title = sanitize(new TextSlice(
                titlePrefix + (StringUtils.hasText(safeName) ? safeName : "منتج"), MAX_TITLE_LENGTH));
        String body = outOfStock
                ? "نفد المخزون بالكامل (0 متبقي)"
                : "الكمية المتبقية: " + alert.remainingStock() + " وحدة";
        NotificationSeed seed = new NotificationSeed(
                alert.sellerId(),
                SellerNotificationType.LOW_STOCK,
                title,
                body,
                alert.productId() != null ? alert.productId().toString() : null,
                "CATALOG",
                buildLowStockMetadata(alert, safeName, outOfStock));
        return materialize(seed, mapper);
    }

    static NotificationSummary toSummary(SellerNotification entity, ObjectMapper mapper) {
        return new NotificationSummary(
                entity.getId(),
                entity.getType(),
                entity.getTitle(),
                entity.getBody(),
                entity.getReferenceId(),
                entity.getChannel(),
                deserializeMetadata(entity.getMetadataJson(), mapper),
                entity.isRead(),
                entity.getCreatedAt());
    }

    private static SellerNotification materialize(NotificationSeed seed, ObjectMapper mapper) {
        SellerNotification entity = new SellerNotification();
        entity.setSellerId(seed.sellerId());
        entity.setType(seed.type());
        entity.setTitle(seed.title());
        entity.setBody(seed.body());
        entity.setReferenceId(seed.referenceId());
        entity.setChannel(seed.channel());
        entity.setMetadataJson(serializeMetadata(seed.metadata(), mapper));
        entity.setRead(false);
        entity.setCreatedAt(Instant.now());
        return entity;
    }

    private static Map<String, Object> buildOrderMetadata(OrderSnapshot snapshot) {
        Order order = snapshot.order();
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("orderId", order.getId().toString());
        metadata.put("orderNumber", snapshot.orderCode());
        if (StringUtils.hasText(snapshot.customerName())) {
            metadata.put("customerName", snapshot.customerName());
        }
        if (StringUtils.hasText(snapshot.itemSummary())) {
            metadata.put("itemSummary", snapshot.itemSummary());
        }
        metadata.put("itemCount", snapshot.totalQty());
        if (order.getTotalAmount() != null) {
            metadata.put("totalAmount", order.getTotalAmount().stripTrailingZeros());
        }
        metadata.put("currency", StringUtils.hasText(order.getCurrency()) ? order.getCurrency() : "MAD");
        return metadata;
    }

    private static Map<String, Object> buildEscalationMetadata(
            UrgentEscalationAlert alert, String channel, String cleanReason) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        if (alert.conversationId() != null) {
            metadata.put("conversationId", alert.conversationId().toString());
        }
        String customerName = sanitize(new TextSlice(alert.customerName(), 80));
        if (StringUtils.hasText(customerName)) {
            metadata.put("customerName", customerName);
        }
        String customerPhone = sanitize(new TextSlice(alert.customerPhone(), 24));
        if (StringUtils.hasText(customerPhone)) {
            metadata.put("customerPhone", customerPhone);
        }
        metadata.put("channel", channel);
        String motif = sanitize(new TextSlice(alert.motif(), 32));
        if (StringUtils.hasText(motif)) {
            metadata.put("motif", motif);
        }
        if (StringUtils.hasText(cleanReason)) {
            metadata.put("reason", cleanReason);
        }
        return metadata;
    }

    private static Map<String, Object> buildLowStockMetadata(
            LowStockAlert alert, String safeName, boolean outOfStock) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        if (alert.productId() != null) {
            metadata.put("productId", alert.productId().toString());
        }
        if (StringUtils.hasText(safeName)) {
            metadata.put("productName", safeName);
        }
        metadata.put("stockQuantity", alert.remainingStock());
        metadata.put("outOfStock", outOfStock);
        metadata.put("threshold", alert.threshold());
        return metadata;
    }

    private static String escalationTitle(UrgentEscalationAlert alert) {
        if (!StringUtils.hasText(alert.motif())) {
            return "تنبيه عاجل: محادثة تحتاج متابعة";
        }
        return switch (alert.motif().trim().toUpperCase()) {
            case "TAKEOVER" -> "طلب تدخّل بشري";
            case "COMPLAINT" -> "تنبيه عاجل: شكاية زبون";
            case "TECHNICAL_ERROR" -> "تنبيه عاجل: توقف المساعد الذكي";
            default -> "تنبيه عاجل: محادثة تحتاج متابعة";
        };
    }

    private static String resolveCustomerLabel(UrgentEscalationAlert alert) {
        String name = sanitize(new TextSlice(alert.customerName(), 80));
        return StringUtils.hasText(name) ? name : sanitize(new TextSlice(alert.customerPhone(), 24));
    }

    private static String buildItemSummary(List<OrderItem> items) {
        if (items == null || items.isEmpty()) {
            return "";
        }
        List<String> parts = new ArrayList<>();
        int limit = Math.min(2, items.size());
        for (int i = 0; i < limit; i++) {
            OrderItem item = items.get(i);
            String product = sanitize(new TextSlice(item.getProductName(), 45));
            if (StringUtils.hasText(product)) {
                int qty = item.getQuantity() != null && item.getQuantity() > 0 ? item.getQuantity() : 1;
                parts.add(product + " ×" + qty);
            }
        }
        if (items.size() > 2) {
            parts.add("+" + (items.size() - 2));
        }
        return String.join("، ", parts);
    }

    private static int countTotalQuantity(List<OrderItem> items) {
        if (items == null || items.isEmpty()) {
            return 0;
        }
        int total = 0;
        for (OrderItem item : items) {
            total += item.getQuantity() != null && item.getQuantity() > 0 ? item.getQuantity() : 1;
        }
        return total;
    }

    private static String formatMoney(Order order) {
        BigDecimal amount = order.getTotalAmount();
        if (amount == null) {
            return "";
        }
        String code = StringUtils.hasText(order.getCurrency()) ? order.getCurrency().trim() : "MAD";
        return amount.stripTrailingZeros().toPlainString() + " " + code;
    }

    private static String resolveChannel(ChannelFallback spec) {
        if (!StringUtils.hasText(spec.channel())) {
            return spec.fallback();
        }
        String clean = spec.channel().trim().toUpperCase();
        return clean.length() <= 24 ? clean : clean.substring(0, 24);
    }

    private static String joinNonBlank(List<String> parts) {
        List<String> nonEmpty = parts.stream().filter(StringUtils::hasText).toList();
        return nonEmpty.isEmpty() ? "—" : String.join(" · ", nonEmpty);
    }

    private static String sanitize(TextSlice slice) {
        if (!StringUtils.hasText(slice.raw())) {
            return "";
        }
        String cleaned = slice.raw().replace('\r', ' ').replace('\n', ' ').trim();
        return cleaned.length() <= slice.limit()
                ? cleaned
                : cleaned.substring(0, Math.max(0, slice.limit() - 1)) + "…";
    }

    private static String serializeMetadata(Map<String, Object> metadata, ObjectMapper mapper) {
        if (mapper == null || metadata.isEmpty()) {
            return null;
        }
        try {
            return mapper.writeValueAsString(metadata);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static Map<String, Object> deserializeMetadata(String json, ObjectMapper mapper) {
        if (!StringUtils.hasText(json) || mapper == null) {
            return null;
        }
        try {
            return mapper.readValue(json, MAP_TYPE);
        } catch (Exception ignored) {
            return null;
        }
    }
}
