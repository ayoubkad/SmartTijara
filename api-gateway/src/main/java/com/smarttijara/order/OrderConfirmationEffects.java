package com.smarttijara.order;

import com.smarttijara.conversation.ConversationOrderConfirmationService;
import com.smarttijara.notification.SellerNotificationDTOs.LowStockAlert;
import com.smarttijara.notification.SellerNotificationService;
import com.smarttijara.product.ProductRepository;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Coordinates conversation status transitions and persistent seller alerts when an order commits. */
@Service
public class OrderConfirmationEffects {

    private final ConversationOrderConfirmationService conversationOrderConfirmation;
    private final SellerNotificationService sellerNotifications;
    private final ProductRepository productRepository;
    private final int lowStockThreshold;

    public OrderConfirmationEffects(
            ConversationOrderConfirmationService conversationOrderConfirmation,
            SellerNotificationService sellerNotifications,
            ProductRepository productRepository,
            @Value("${smarttijara.inventory.low-stock-threshold:5}") int lowStockThreshold) {
        this.conversationOrderConfirmation = conversationOrderConfirmation;
        this.sellerNotifications = sellerNotifications;
        this.productRepository = productRepository;
        this.lowStockThreshold = Math.max(0, lowStockThreshold);
    }

    public void onConfirmedOrderCreated(
            Order order, List<OrderItemPreparationService.StockDemand> stockDemands) {
        if (order == null || order.getSellerId() == null) {
            return;
        }
        String channel = transitionConversation(order);
        notifyOrderConfirmed(order, channel);
        notifyLowStockIfNeeded(order.getSellerId(), stockDemands);
    }

    private String transitionConversation(Order order) {
        if (conversationOrderConfirmation == null) {
            return null;
        }
        return conversationOrderConfirmation
                .markOrderConfirmed(order.getSellerId(), order.getConversationId(), order.getDeliveryPhone())
                .orElse(null);
    }

    private void notifyOrderConfirmed(Order order, String channel) {
        if (sellerNotifications != null) {
            sellerNotifications.recordOrderConfirmed(order, channel);
        }
    }

    private void notifyLowStockIfNeeded(
            UUID sellerId, List<OrderItemPreparationService.StockDemand> stockDemands) {
        if (!canCheckLowStock(stockDemands)) {
            return;
        }
        for (OrderItemPreparationService.StockDemand demand : stockDemands) {
            checkSingleProductStock(sellerId, demand);
        }
    }

    private boolean canCheckLowStock(List<OrderItemPreparationService.StockDemand> stockDemands) {
        return sellerNotifications != null && productRepository != null && stockDemands != null;
    }

    private void checkSingleProductStock(UUID sellerId, OrderItemPreparationService.StockDemand demand) {
        if (demand.productId() == null) {
            return;
        }
        productRepository.findCurrentStockQuantity(sellerId, demand.productId())
                .filter(remaining -> remaining <= lowStockThreshold)
                .ifPresent(remaining -> sellerNotifications.recordLowStockAlert(new LowStockAlert(
                        sellerId, demand.productId(), demand.productName(), remaining, lowStockThreshold)));
    }
}
