package com.smarttijara.order;

import com.fasterxml.jackson.annotation.JsonAlias;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.util.StringUtils;

public class OrderDTOs {

    public enum OrderErrorCode {
        NO_AMENDABLE_ORDER, AMBIGUOUS_TARGET_ORDER, ORDER_NOT_AMENDABLE, EMPTY_CART_NOT_ALLOWED, NO_CHANGES_REQUESTED,
        LOCK_TIMEOUT,
        INSUFFICIENT_STOCK,
        UNCATALOGED_ITEM,
        INVALID_ORDER_STATUS_TRANSITION
    }

    public record OrderErrorResponse(
            OrderErrorCode errorCode,
            String message,
            String failedProductName,
            Integer availableStock
    ) {}

    public record OrderItemRequest(
            UUID productId,
            @NotBlank @Size(max = 255) String productName,
            @Min(1) Integer quantity,
            @DecimalMin("0.00") BigDecimal agreedUnitPrice
    ) {
        public OrderItemRequest(UUID productId, String productName, Integer quantity) {
            this(productId, productName, quantity, null);
        }
    }

    public record CreateOrderRequest(
            @NotNull UUID sellerId,
            UUID conversationId,
            @NotBlank @Size(max = 64) @Pattern(regexp = "^[A-Za-z0-9._:-]+$") String idempotencyKey,
            @NotBlank @Size(max = 150) @JsonAlias("customerName") String deliveryName,
            @NotBlank @Size(max = 30) @JsonAlias({"phone", "phoneNumber", "customerPhone"}) String deliveryPhone,
            // Accepted only for backwards-compatible deserialization. Buyer identity is never resolved from it.
            @Size(max = 30) String whatsappPhone,
            @NotBlank @Size(max = 100) @JsonAlias("city") String shippingCity,
            @NotBlank @Size(max = 1000) @JsonAlias("address") String shippingAddress,
            UUID productId,
            @Size(max = 255) String productName,
            @Min(1) Integer quantity,
            @DecimalMin("0.00") BigDecimal agreedUnitPrice,
            List<OrderItemRequest> items,
            @Size(max = 20) String source,
            UUID checkoutId,
            @Size(max = 512) String sourceMessageId,
            UUID requestId,
            @Min(0) Long aiEpoch,
            UUID purchaseId,
            @Size(max = 64) String purchaseFingerprint
    ) {
        public CreateOrderRequest(UUID sellerId, UUID conversationId, String idempotencyKey,
                String deliveryName, String deliveryPhone, String whatsappPhone, String shippingCity,
                String shippingAddress, UUID productId, String productName, Integer quantity,
                BigDecimal agreedUnitPrice, List<OrderItemRequest> items, String source,
                UUID checkoutId, String sourceMessageId, UUID requestId, Long aiEpoch) {
            this(sellerId, conversationId, idempotencyKey, deliveryName, deliveryPhone, whatsappPhone,
                    shippingCity, shippingAddress, productId, productName, quantity, agreedUnitPrice, items, source,
                    checkoutId, sourceMessageId, requestId, aiEpoch, null, null);
        }
        public CreateOrderRequest(UUID sellerId, UUID conversationId, String idempotencyKey,
                String deliveryName, String deliveryPhone, String whatsappPhone, String shippingCity,
                String shippingAddress, UUID productId, String productName, Integer quantity,
                BigDecimal agreedUnitPrice, List<OrderItemRequest> items, String source,
                UUID checkoutId, String sourceMessageId, UUID requestId) {
            this(sellerId, conversationId, idempotencyKey, deliveryName, deliveryPhone, whatsappPhone,
                    shippingCity, shippingAddress, productId, productName, quantity, agreedUnitPrice, items, source,
                    checkoutId, sourceMessageId, requestId, null);
        }
        public CreateOrderRequest(UUID sellerId, UUID conversationId, String idempotencyKey,
                String deliveryName, String deliveryPhone, String whatsappPhone, String shippingCity,
                String shippingAddress, UUID productId, String productName, Integer quantity,
                BigDecimal agreedUnitPrice, List<OrderItemRequest> items, String source) {
            this(sellerId, conversationId, idempotencyKey, deliveryName, deliveryPhone, whatsappPhone,
                    shippingCity, shippingAddress, productId, productName, quantity, agreedUnitPrice, items, source,
                    null, null, null);
        }
        public CreateOrderRequest(
                UUID sellerId,
                UUID conversationId,
                String idempotencyKey,
                String deliveryName,
                String deliveryPhone,
                String whatsappPhone,
                String shippingCity,
                String shippingAddress,
                UUID productId,
                String productName,
                Integer quantity,
                BigDecimal agreedUnitPrice,
                List<OrderItemRequest> items
        ) {
            this(sellerId, conversationId, idempotencyKey, deliveryName, deliveryPhone, whatsappPhone, shippingCity, shippingAddress, productId, productName, quantity, agreedUnitPrice, items, null);
        }

        public CreateOrderRequest(
                UUID sellerId,
                UUID conversationId,
                String idempotencyKey,
                String deliveryName,
                String deliveryPhone,
                String whatsappPhone,
                String shippingCity,
                String shippingAddress,
                UUID productId,
                String productName,
                Integer quantity,
                BigDecimal agreedUnitPrice
        ) {
            this(sellerId, conversationId, idempotencyKey, deliveryName, deliveryPhone, whatsappPhone, shippingCity, shippingAddress, productId, productName, quantity, agreedUnitPrice, null, null);
        }

        public CreateOrderRequest(
                UUID sellerId,
                UUID conversationId,
                String idempotencyKey,
                String deliveryName,
                String deliveryPhone,
                String shippingCity,
                String shippingAddress,
                UUID productId,
                String productName,
                Integer quantity,
                BigDecimal agreedUnitPrice
        ) {
            this(sellerId, conversationId, idempotencyKey, deliveryName, deliveryPhone, null, shippingCity, shippingAddress, productId, productName, quantity, agreedUnitPrice, null);
        }

        public List<OrderItemRequest> getEffectiveItems() {
            if (items != null && !items.isEmpty()) {
                return items;
            }
            if (StringUtils.hasText(productName)) {
                return List.of(new OrderItemRequest(
                        productId,
                        productName,
                        quantity != null ? quantity : 1,
                        agreedUnitPrice
                ));
            }
            return List.of();
        }
    }

    public record OrderItemResponse(
            UUID id,
            UUID productId,
            String productName,
            BigDecimal unitPrice,
            BigDecimal agreedUnitPrice,
            BigDecimal discountAmount,
            int quantity,
            BigDecimal subtotal,
            Boolean catalogMatched
    ) {
        public static OrderItemResponse fromEntity(OrderItem item) {
            return new OrderItemResponse(
                    item.getId(),
                    item.getProductId(),
                    item.getProductName(),
                    item.getUnitPrice(),
                    item.getAgreedUnitPrice(),
                    item.getDiscountAmount(),
                    item.getQuantity(),
                    item.getSubtotal(),
                    item.getCatalogMatched() != null ? item.getCatalogMatched() : true
            );
        }
    }

    public record OrderResponse(
            UUID id,
            String orderNumber,
            UUID sellerId,
            UUID conversationId,
            String deliveryName,
            String deliveryPhone,
            String shippingCity,
            String shippingAddress,
            String currency,
            BigDecimal subtotalAmount,
            BigDecimal discountAmount,
            BigDecimal totalAmount,
            OrderStatus status,
            List<OrderItemResponse> items,
            Instant createdAt,
            boolean duplicate,
            String existingOrderNumber,
            Integer existingQuantity,
            String cancelReason,
            Boolean amendmentNotificationSent
    ) {
        public static OrderResponse fromEntity(Order order, boolean duplicate) {
            return fromEntity(order, duplicate, null, null, null);
        }

        public static OrderResponse fromEntity(Order order, boolean duplicate, String existingOrderNumber, Integer existingQuantity, Boolean amendmentNotificationSent) {
            List<OrderItemResponse> itemResponses = order.getItems() != null
                    ? order.getItems().stream().map(OrderItemResponse::fromEntity).toList()
                    : List.of();

            return new OrderResponse(
                    order.getId(),
                    order.formattedOrderNumber(),
                    order.getSellerId(),
                    order.getConversationId(),
                    order.getDeliveryName(),
                    order.getDeliveryPhone(),
                    order.getShippingCity(),
                    order.getShippingAddress(),
                    order.getCurrency(),
                    order.getSubtotalAmount(),
                    order.getDiscountAmount(),
                    order.getTotalAmount(),
                    order.getStatus(),
                    itemResponses,
                    order.getCreatedAt(),
                    duplicate,
                    existingOrderNumber,
                    existingQuantity,
                    order.getCancelReason(),
                    amendmentNotificationSent
            );
        }
    }

    public record UpdateOrderStatusRequest(
            @NotNull OrderStatus status,
            @Size(max = 100, message = "cancellationReason must not exceed 100 characters")
            @JsonAlias({"cancellationReason", "cancel_reason", "reason"})
            String cancellationReason
    ) {
        public UpdateOrderStatusRequest(OrderStatus status) {
            this(status, null);
        }
    }
}
