package com.smarttijara.order;

import static com.smarttijara.conversation.ConversationStreamConstants.PUB_CHANNEL_PREFIX;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.auth.SellerRepository;
import com.smarttijara.conversation.Conversation;
import com.smarttijara.conversation.ConversationRepository;
import com.smarttijara.product.ProductRepository;
import com.smarttijara.webhook.EvolutionApiService;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

@Slf4j
@Service
public class OrderService {

    public static final String DASHBOARD_OVERVIEW_CACHE_KEY_PREFIX = "smarttijara:dashboard:overview:v6:";

    private static final Set<OrderStatus> EXCLUDED_ACTIVE_STATUSES = Set.of(
            OrderStatus.CANCELLED,
            OrderStatus.DELIVERED,
            OrderStatus.SHIPPED
    );

    private static final Map<OrderStatus, Set<OrderStatus>> ALLOWED_TRANSITIONS = Map.of(
            OrderStatus.CONFIRMED, Set.of(OrderStatus.SHIPPED, OrderStatus.DELIVERED, OrderStatus.CANCELLED),
            OrderStatus.SHIPPED, Set.of(OrderStatus.DELIVERED, OrderStatus.CONFIRMED, OrderStatus.CANCELLED),
            OrderStatus.DELIVERED, Set.of(OrderStatus.CONFIRMED, OrderStatus.CANCELLED),
            OrderStatus.CANCELLED, Set.of()
    );

    private final OrderRepository orderRepository;
    private final OrderItemRepository orderItemRepository;
    private final ProductRepository productRepository;
    private final ConversationRepository conversationRepository;
    private final StringRedisTemplate redisTemplate;
    private final PlatformTransactionManager transactionManager;
    private final ObjectMapper objectMapper;
    private TransactionTemplate transactionTemplate;
    private SellerOrderNotificationService sellerOrderNotifications;
    private CheckoutContextService checkoutContext;
    private WhatsAppPurchaseService whatsAppPurchases;
    private OrderItemPreparationService itemPreparation;
    private OrderConfirmationEffects confirmationEffects;

    @Autowired
    public void setItemPreparation(OrderItemPreparationService itemPreparation) {
        this.itemPreparation = itemPreparation;
    }

    @Autowired
    public void setCheckoutContext(CheckoutContextService checkoutContext) {
        this.checkoutContext = checkoutContext;
    }

    @Autowired
    public void setWhatsAppPurchases(WhatsAppPurchaseService whatsAppPurchases) {
        this.whatsAppPurchases = whatsAppPurchases;
    }

    @Autowired
    public void setSellerOrderNotifications(SellerOrderNotificationService sellerOrderNotifications) {
        this.sellerOrderNotifications = sellerOrderNotifications;
    }

    @Autowired(required = false)
    public void setOrderConfirmationEffects(OrderConfirmationEffects confirmationEffects) {
        this.confirmationEffects = confirmationEffects;
    }

    @Autowired
    public OrderService(
            OrderRepository orderRepository,
            OrderItemRepository orderItemRepository,
            ProductRepository productRepository,
            SellerRepository sellerRepository,
            ConversationRepository conversationRepository,
            StringRedisTemplate redisTemplate,
            EvolutionApiService evolutionApiService,
            PlatformTransactionManager transactionManager,
            ObjectMapper objectMapper
    ) {
        this.orderRepository = orderRepository;
        this.orderItemRepository = orderItemRepository;
        this.productRepository = productRepository;
        this.itemPreparation = new OrderItemPreparationService(productRepository, sellerRepository);
        this.conversationRepository = conversationRepository;
        this.redisTemplate = redisTemplate;
        this.transactionManager = transactionManager;
        this.objectMapper = objectMapper != null ? objectMapper : new ObjectMapper();
    }

    public OrderService(
            OrderRepository orderRepository,
            OrderItemRepository orderItemRepository,
            ProductRepository productRepository,
            SellerRepository sellerRepository,
            ConversationRepository conversationRepository,
            StringRedisTemplate redisTemplate,
            EvolutionApiService evolutionApiService,
            PlatformTransactionManager transactionManager
    ) {
        this(orderRepository, orderItemRepository, productRepository, sellerRepository,
                conversationRepository, redisTemplate, evolutionApiService, transactionManager, new ObjectMapper());
    }

    public OrderService(
            OrderRepository orderRepository,
            OrderItemRepository orderItemRepository,
            ProductRepository productRepository,
            SellerRepository sellerRepository,
            ConversationRepository conversationRepository,
            StringRedisTemplate redisTemplate,
            EvolutionApiService evolutionApiService
    ) {
        this(orderRepository, orderItemRepository, productRepository, sellerRepository,
                conversationRepository, redisTemplate, evolutionApiService, null, new ObjectMapper());
    }

    private OrderCreationExecutor creationExecutor() {
        return new OrderCreationExecutor(new OrderCreationExecutor.CreationDependencies(
                orderRepository, orderItemRepository, productRepository, conversationRepository,
                redisTemplate, itemPreparation, whatsAppPurchases, sellerOrderNotifications,
                confirmationEffects, this));
    }

    <T> T executeInTransaction(Supplier<T> action) {
        if (transactionTemplate == null && transactionManager != null) {
            transactionTemplate = new TransactionTemplate(transactionManager);
        }
        if (transactionTemplate != null) {
            return transactionTemplate.execute(status -> action.get());
        }
        return action.get();
    }

    void runAfterCommit(Runnable hook) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    hook.run();
                }
            });
            return;
        }
        hook.run();
    }

    public OrderDTOs.OrderResponse createOrder(OrderDTOs.CreateOrderRequest req) {
        if ("AI".equalsIgnoreCase(req.source()) && req.conversationId() != null) {
            return createAiConversationOrder(req);
        }
        return creationExecutor().createValidatedOrder(req, null);
    }

    private OrderDTOs.OrderResponse createAiConversationOrder(OrderDTOs.CreateOrderRequest req) {
        Conversation conversation = conversationRepository.findBySellerIdAndId(req.sellerId(), req.conversationId())
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Conversation not found for the current seller"));
        if (conversation.isInstagram()) {
            if (checkoutContext == null) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "CHECKOUT_NOT_READY");
            }
            return executeAuthorizedCheckout(req, null, checkoutContext::authorize, checkoutContext::consume);
        }
        if (whatsAppPurchases != null) {
            return executeAuthorizedCheckout(req, conversation, whatsAppPurchases::authorize, whatsAppPurchases::consume);
        }
        throw new ResponseStatusException(HttpStatus.CONFLICT, "PURCHASE_AUTH_UNAVAILABLE");
    }

    // Quote authorization, stock/order writes and checkout consumption commit together.
    // The conversation row is also the existing takeover/resolve serialization boundary.
    private OrderDTOs.OrderResponse executeAuthorizedCheckout(
            OrderDTOs.CreateOrderRequest req,
            Conversation ownedConversation,
            UnaryOperator<OrderDTOs.CreateOrderRequest> authorizer,
            BiConsumer<OrderDTOs.CreateOrderRequest, OrderDTOs.OrderResponse> consumer) {
        return executeInTransaction(() -> {
            OrderDTOs.CreateOrderRequest canonical = authorizer.apply(req);
            Order existing = orderRepository
                    .findBySellerIdAndIdempotencyKey(canonical.sellerId(), canonical.idempotencyKey())
                    .orElse(null);
            OrderDTOs.OrderResponse response = existing == null
                    ? creationExecutor().createValidatedOrder(canonical, ownedConversation)
                    : OrderDTOs.OrderResponse.fromEntity(existing, true);
            consumer.accept(canonical, response);
            return response;
        });
    }

    @Transactional(readOnly = true)
    public Page<OrderDTOs.OrderResponse> listOrders(UUID sellerId, int page, int size) {
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), 100);
        Page<Order> orders = orderRepository.findBySellerIdOrderByCreatedAtDesc(
                sellerId, PageRequest.of(safePage, safeSize));
        return orders.map(o -> OrderDTOs.OrderResponse.fromEntity(o, false));
    }

    @Transactional(readOnly = true)
    public List<OrderDTOs.OrderResponse> listCustomerOrders(UUID sellerId, UUID conversationId) {
        if (conversationId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "conversationId is required");
        }
        Conversation customer = conversationRepository.findBySellerIdAndId(sellerId, conversationId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Customer conversation not found for the current seller"));
        return orderRepository.findBySellerIdAndConversationIdOrderByCreatedAtDesc(sellerId, customer.getId())
                .stream()
                .map(o -> OrderDTOs.OrderResponse.fromEntity(o, false))
                .toList();
    }

    @Transactional
    public OrderDTOs.OrderResponse updateOrderStatus(
            UUID sellerId, UUID orderId, OrderStatus newStatus, String cancellationReason) {
        Order order = orderRepository.lockBySellerIdAndId(sellerId, orderId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Order not found with id: " + orderId));
        if (order.getStatus() == newStatus) {
            return OrderDTOs.OrderResponse.fromEntity(order, false);
        }
        validateStatusTransition(order, newStatus);
        validateCancellationReason(cancellationReason);

        Instant now = Instant.now();
        OrderStatus previousStatus = order.getStatus();
        order.setStatus(newStatus);
        order.setUpdatedAt(now);
        maybeQueueConfirmedNotification(sellerId, orderId, previousStatus, newStatus);
        if (newStatus == OrderStatus.CANCELLED) {
            restockCancelledOrder(order, sellerId, cancellationReason, now);
        }
        final Order updatedOrder = order;
        runAfterCommit(() -> {
            evictDashboardCache(sellerId);
            publishOrderEvent(updatedOrder, "order.updated");
        });
        return OrderDTOs.OrderResponse.fromEntity(order, false);
    }

    private static void validateStatusTransition(Order order, OrderStatus newStatus) {
        Set<OrderStatus> allowed = ALLOWED_TRANSITIONS.getOrDefault(order.getStatus(), Set.of());
        if (!allowed.contains(newStatus)) {
            log.warn("Invalid order status transition for order id={} ({}): current={}, requested={}",
                    order.getId(), order.formattedOrderNumber(), order.getStatus(), newStatus);
            throw new OrderServiceException(
                    OrderDTOs.OrderErrorCode.INVALID_ORDER_STATUS_TRANSITION,
                    String.format("Cannot transition order %s from %s to %s",
                            order.formattedOrderNumber(), order.getStatus(), newStatus));
        }
    }

    private static void validateCancellationReason(String cancellationReason) {
        if (cancellationReason != null && cancellationReason.trim().length() > 100) {
            throw new IllegalArgumentException("cancellationReason must not exceed 100 characters");
        }
    }

    private void maybeQueueConfirmedNotification(
            UUID sellerId, UUID orderId, OrderStatus previousStatus, OrderStatus newStatus) {
        if (newStatus != OrderStatus.CONFIRMED || sellerOrderNotifications == null) return;
        boolean reopenAsNotDelivered = previousStatus == OrderStatus.SHIPPED || previousStatus == OrderStatus.DELIVERED;
        if (!reopenAsNotDelivered) {
            orderRepository.flush();
            sellerOrderNotifications.queueConfirmed(sellerId, orderId);
        }
    }

    private void restockCancelledOrder(Order order, UUID sellerId, String cancellationReason, Instant now) {
        order.setCancelReason(StringUtils.hasText(cancellationReason) ? cancellationReason.trim() : null);
        log.info("Restocking items for cancelled order id={} orderNumber={}",
                order.getId(), order.formattedOrderNumber());
        List<OrderItem> items = orderItemRepository.findByOrderId(order.getId());
        for (OrderItem item : items.stream().sorted(Comparator.comparing(i -> String.valueOf(i.getProductId()))).toList()) {
            if (item.getProductId() != null) {
                productRepository.restockAtomically(item.getProductId(), sellerId, item.getQuantity(), now);
            }
        }
    }

    @Transactional
    public OrderDTOs.OrderResponse updateOrderStatus(UUID sellerId, UUID orderId, OrderStatus newStatus) {
        return updateOrderStatus(sellerId, orderId, newStatus, null);
    }

    void evictDashboardCache(UUID sellerId) {
        if (redisTemplate == null || sellerId == null) return;
        try {
            redisTemplate.delete(DASHBOARD_OVERVIEW_CACHE_KEY_PREFIX + sellerId);
            log.info("Evicted dashboard cache for sellerId={}", sellerId);
        } catch (Exception e) {
            log.warn("Failed to evict dashboard cache for sellerId={}: {}", sellerId, e.getMessage());
        }
    }

    void publishOrderEvent(Order order, String eventType) {
        if (!canPublishOrderEvent(order)) return;
        try {
            Map<String, Object> payload = Map.of(
                    "type", eventType,
                    "orderId", order.getId().toString(),
                    "orderNumber", order.formattedOrderNumber(),
                    "totalAmount", order.getTotalAmount(),
                    "status", order.getStatus().name());
            String json = objectMapper.writeValueAsString(payload);
            Map<String, String> event = new HashMap<>();
            event.put("event", eventType);
            event.put("data", json);
            event.put("payload", json);
            redisTemplate.convertAndSend(PUB_CHANNEL_PREFIX + order.getSellerId(), objectMapper.writeValueAsString(event));
            log.info("Published {} event for sellerId={} orderId={}", eventType, order.getSellerId(), order.getId());
        } catch (Exception e) {
            log.warn("Failed to publish {} event for sellerId={}: {}", eventType, order.getSellerId(), e.getMessage());
        }
    }

    private boolean canPublishOrderEvent(Order order) {
        return redisTemplate != null && order != null && order.getSellerId() != null;
    }

    @Transactional(readOnly = true)
    public List<OrderDTOs.OrderResponse> listActiveCustomerOrders(UUID sellerId, UUID conversationId) {
        conversationRepository.findBySellerIdAndId(sellerId, conversationId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Conversation not found for the current seller"));
        return orderRepository.findActiveOrdersForCustomer(sellerId, conversationId, EXCLUDED_ACTIVE_STATUSES)
                .stream()
                .map(o -> OrderDTOs.OrderResponse.fromEntity(o, false))
                .toList();
    }
}
