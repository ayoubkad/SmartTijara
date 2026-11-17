package com.smarttijara.order;

import com.smarttijara.auth.PhoneNumberUtils;
import com.smarttijara.common.PhoneNormalizer;
import com.smarttijara.conversation.Conversation;
import com.smarttijara.conversation.ConversationRepository;
import com.smarttijara.conversation.ConversationService;
import com.smarttijara.conversation.MessageClassifier;
import com.smarttijara.order.OrderItemPreparationService.CatalogRequirement;
import com.smarttijara.order.OrderItemPreparationService.PreparedItem;
import com.smarttijara.order.OrderItemPreparationService.PreparedOrder;
import com.smarttijara.product.Product;
import com.smarttijara.product.ProductRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

@Slf4j(topic = "com.smarttijara.order.OrderService")
final class OrderCreationExecutor {
    private static final int MAX_LOCK_ATTEMPTS = 15;
    private static final RedisScript<Long> UNLOCK_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class
    );

    private final CreationDependencies deps;

    OrderCreationExecutor(CreationDependencies deps) {
        this.deps = deps;
    }

    record CreationDependencies(
            OrderRepository orderRepository,
            OrderItemRepository orderItemRepository,
            ProductRepository productRepository,
            ConversationRepository conversationRepository,
            StringRedisTemplate redisTemplate,
            OrderItemPreparationService itemPreparation,
            WhatsAppPurchaseService whatsAppPurchases,
            SellerOrderNotificationService sellerOrderNotifications,
            OrderConfirmationEffects confirmationEffects,
            OrderService orderService
    ) {}

    private record ConversationCheckResult(boolean instagramOrder) {}

    private record OrderLockToken(String lockTarget, String lockKey, String lockToken, boolean acquired) {}

    private record OrderIdTimestamp(UUID orderId, Instant timestamp) {}

    OrderDTOs.OrderResponse createValidatedOrder(
            OrderDTOs.CreateOrderRequest req, Conversation ownedConversation) {
        log.info("Processing order creation for sellerId={} idempotencyKey={}",
                req.sellerId(), req.idempotencyKey());
        boolean aiOrder = "AI".equalsIgnoreCase(req.source());
        if (aiOrder && req.conversationId() == null) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "conversationId is required for AI-created orders");
        }
        ConversationCheckResult check = resolveConversationContext(req, ownedConversation);
        PreparedOrder prepared = prepareOrderItems(req, aiOrder, check.instagramOrder());
        // Delivery contact belongs to this order. Buyer identity comes only from the seller-scoped conversation above.
        var command = new CreateOrderCommand(
                req,
                prepared,
                PhoneNormalizer.normalizeMoroccan(req.deliveryPhone()),
                req.conversationId(),
                aiOrder && !check.instagramOrder()
        );
        return executeWithDistributedLock(command);
    }

    private ConversationCheckResult resolveConversationContext(
            OrderDTOs.CreateOrderRequest req, Conversation ownedConversation) {
        if (req.conversationId() == null) {
            return new ConversationCheckResult(false);
        }
        Conversation conversation = ownedConversation != null
                ? ownedConversation
                : deps.conversationRepository().findBySellerIdAndId(req.sellerId(), req.conversationId())
                        .orElseThrow(() -> new ResponseStatusException(
                                HttpStatus.NOT_FOUND, "Conversation not found for the current seller"));
        if (conversation.isInstagram()) {
            validateInstagramCheckoutPhone(conversation, req);
            return new ConversationCheckResult(true);
        }
        return new ConversationCheckResult(false);
    }

    private static void validateInstagramCheckoutPhone(
            Conversation conversation, OrderDTOs.CreateOrderRequest req) {
        String checkoutPhone = PhoneNumberUtils.normalize(req.deliveryPhone());
        if (!PhoneNumberUtils.isValid(checkoutPhone)
                || checkoutPhone.equals(conversation.getProviderExternalId())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "INSTAGRAM_CHECKOUT_PHONE_REQUIRED");
        }
    }

    private PreparedOrder prepareOrderItems(
            OrderDTOs.CreateOrderRequest req, boolean aiOrder, boolean instagramOrder) {
        PreparedOrder prepared = deps.itemPreparation().prepare(req.sellerId(), req.getEffectiveItems(),
                aiOrder ? CatalogRequirement.REQUIRE_CATALOG : CatalogRequirement.ALLOW_CUSTOM);
        if (shouldVerifyWhatsAppPurchase(aiOrder, instagramOrder)) {
            deps.whatsAppPurchases().verifyPrepared(req, prepared);
        }
        return prepared;
    }

    private boolean shouldVerifyWhatsAppPurchase(boolean aiOrder, boolean instagramOrder) {
        return aiOrder && !instagramOrder && deps.whatsAppPurchases() != null;
    }

    private OrderDTOs.OrderResponse executeWithDistributedLock(CreateOrderCommand command) {
        OrderLockToken lock = acquireCreationLock(command.request());
        try {
            return deps.orderService().executeInTransaction(() -> doCreateOrderUnderLock(command));
        } finally {
            releaseCreationLock(lock);
        }
    }

    // Concurrency Guard: Distributed lock outside transaction to protect Hikari pool.
    // A confirmed quote already owns the durable conversation row lock; reacquiring
    // Redis here could invert the existing manual checkout lock order.
    private OrderLockToken acquireCreationLock(OrderDTOs.CreateOrderRequest req) {
        UUID conversationId = req.conversationId();
        String lockTarget = conversationId != null ? conversationId.toString() : "request:" + req.idempotencyKey();
        String lockKey = "smarttijara:order:lock:" + req.sellerId() + ":" + lockTarget;
        String lockToken = UUID.randomUUID().toString();
        if (!shouldAcquireDistributedLock(req, lockTarget)) {
            return new OrderLockToken(lockTarget, lockKey, lockToken, false);
        }
        boolean acquired = pollDistributedLock(req, lockTarget, lockKey, lockToken);
        return new OrderLockToken(lockTarget, lockKey, lockToken, acquired);
    }

    private boolean shouldAcquireDistributedLock(OrderDTOs.CreateOrderRequest req, String lockTarget) {
        if (req.checkoutId() != null || req.purchaseId() != null) return false;
        return deps.redisTemplate() != null && StringUtils.hasText(lockTarget);
    }

    private boolean pollDistributedLock(
            OrderDTOs.CreateOrderRequest req, String lockTarget, String lockKey, String lockToken) {
        int attempts = 0;
        while (attempts < MAX_LOCK_ATTEMPTS) {
            try {
                Boolean acquired = deps.redisTemplate().opsForValue()
                        .setIfAbsent(lockKey, lockToken, Duration.ofSeconds(10));
                if (Boolean.TRUE.equals(acquired)) return true;
                attempts++;
                Thread.sleep(100);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return false;
            } catch (Exception e) {
                log.warn("Redis distributed lock check failed: {}", e.getMessage());
                return false; // fallback gracefully if Redis is unavailable
            }
        }
        log.warn("Order creation lock timeout for sellerId={} target={}", req.sellerId(), lockTarget);
        throw new OrderServiceException(OrderDTOs.OrderErrorCode.LOCK_TIMEOUT,
                "An order is currently being processed for this customer. Please retry in a moment.");
    }

    private void releaseCreationLock(OrderLockToken lock) {
        if (!lock.acquired() || deps.redisTemplate() == null) return;
        try {
            deps.redisTemplate().execute(UNLOCK_SCRIPT, List.of(lock.lockKey()), lock.lockToken());
        } catch (Exception e) {
            log.warn("Failed to release order creation lock {}: {}", lock.lockKey(), e.getMessage());
        }
    }

    OrderDTOs.OrderResponse doCreateOrderUnderLock(CreateOrderCommand command) {
        OrderDTOs.CreateOrderRequest req = command.request();
        OrderDTOs.OrderResponse preExisting = verifyAiEligibilityUnderLock(command);
        if (preExisting != null) return preExisting;

        // STEP 1 (Anti-TOCTOU): Idempotent Reservation via INSERT ON CONFLICT DO NOTHING
        var idTimestamp = new OrderIdTimestamp(UUID.randomUUID(), Instant.now());
        if (insertOrderRow(idTimestamp, command) == 0) {
            return loadExistingDuplicateOrder(req);
        }
        decrementStockForOrder(idTimestamp, command);
        Order managedOrder = persistOrderItems(idTimestamp.orderId(), command.prepared().items());
        reserveConfirmedNotification(managedOrder);
        applyConfirmationEffects(managedOrder, command.prepared().stockDemands());
        deps.orderService().runAfterCommit(() -> onOrderCreated(managedOrder));

        log.info("Order successfully created orderId={} orderNumber={} totalAmount={} MAD itemsCount={}",
                managedOrder.getId(), managedOrder.formattedOrderNumber(),
                managedOrder.getTotalAmount(), command.prepared().items().size());
        return OrderDTOs.OrderResponse.fromEntity(managedOrder, false);
    }

    private OrderDTOs.OrderResponse verifyAiEligibilityUnderLock(CreateOrderCommand command) {
        if (!command.requireAiEligibility() || command.conversationId() == null) {
            return null;
        }
        OrderDTOs.CreateOrderRequest req = command.request();
        // Serialize the business commit with takeover/resolve, using their same row lock.
        // Instagram quoted orders already hold this lock through authorize/proof.
        Conversation current = deps.conversationRepository().lockBySellerIdAndId(req.sellerId(), command.conversationId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Conversation not found for the current seller"));
        if (isEligibleAiConversation(current) && currentWhatsAppAiEpoch(req)) {
            return null;
        }
        // Returning a committed receipt is not a new autonomous business action.
        Order existing = deps.orderRepository()
                .findBySellerIdAndIdempotencyKey(req.sellerId(), req.idempotencyKey())
                .orElse(null);
        if (existing != null) return OrderDTOs.OrderResponse.fromEntity(existing, true);
        throw new ResponseStatusException(HttpStatus.CONFLICT, "CHECKOUT_STATE_CHANGED");
    }

    private static boolean isEligibleAiConversation(Conversation current) {
        return MessageClassifier.isAiManagedStatus(current.getStatus());
    }

    private boolean currentWhatsAppAiEpoch(OrderDTOs.CreateOrderRequest request) {
        if (request.aiEpoch() == null) return true; // Preserve callers predating the existing epoch contract.
        if (request.aiEpoch() < 0 || deps.redisTemplate() == null) return false;
        try {
            String key = ConversationService.whatsAppAiEpochKey(request.sellerId(), request.conversationId());
            String value = deps.redisTemplate().opsForValue().get(key);
            long epoch = value == null ? 0 : Long.parseLong(value);
            return epoch >= 0 && epoch == request.aiEpoch();
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private int insertOrderRow(OrderIdTimestamp idTimestamp, CreateOrderCommand command) {
        OrderDTOs.CreateOrderRequest req = command.request();
        PreparedOrder prepared = command.prepared();
        return deps.orderRepository().insertOrderIfAbsent(
                idTimestamp.orderId(),
                req.sellerId(),
                command.conversationId(),
                req.idempotencyKey(),
                req.deliveryName(),
                command.deliveryPhone(),
                req.shippingCity(),
                req.shippingAddress(),
                "MAD",
                prepared.subtotal(),
                prepared.discount(),
                prepared.total(),
                OrderStatus.CONFIRMED.name(),
                idTimestamp.timestamp(),
                idTimestamp.timestamp()
        );
    }

    private OrderDTOs.OrderResponse loadExistingDuplicateOrder(OrderDTOs.CreateOrderRequest req) {
        log.info("Duplicate order detected for sellerId={} key={}. Returning existing order without side-effects.",
                req.sellerId(), req.idempotencyKey());
        Order existing = deps.orderRepository().findBySellerIdAndIdempotencyKey(req.sellerId(), req.idempotencyKey())
                .orElseThrow(() -> new IllegalStateException("Order should exist upon idempotency conflict"));
        return OrderDTOs.OrderResponse.fromEntity(existing, true);
    }

    private void decrementStockForOrder(OrderIdTimestamp idTimestamp, CreateOrderCommand command) {
        UUID sellerId = command.request().sellerId();
        // Aggregate repeated products and acquire inventory rows in a stable order.
        // Atomic NULL-safe decrements still happen only after the idempotent reservation.
        for (OrderItemPreparationService.StockDemand demand : command.prepared().stockDemands()) {
            int stockDecremented = deps.productRepository().decrementStockAtomically(
                    demand.productId(), sellerId, demand.quantity(), idTimestamp.timestamp());
            if (stockDecremented == 0) {
                log.warn("Insufficient stock for product id={} requestedQty={}", demand.productId(), demand.quantity());
                Product currentProd = deps.productRepository().findBySellerIdAndId(sellerId, demand.productId()).orElse(null);
                int availableStock = currentProd != null && currentProd.getStockQuantity() != null
                        ? currentProd.getStockQuantity() : 0;
                throw new InsufficientStockException("Insufficient stock for product: " + demand.productName(),
                        demand.productName(), availableStock);
            }
        }
    }

    private Order persistOrderItems(UUID orderId, List<PreparedItem> preparedItems) {
        Order managedOrder = deps.orderRepository().findById(orderId)
                .orElseThrow(() -> new IllegalStateException("Newly inserted order must be retrievable"));
        for (PreparedItem pi : preparedItems) {
            OrderItem item = toOrderItemEntity(managedOrder, pi);
            deps.orderItemRepository().save(item);
            managedOrder.getItems().add(item);
        }
        return managedOrder;
    }

    private static OrderItem toOrderItemEntity(Order managedOrder, PreparedItem pi) {
        OrderItem item = new OrderItem();
        item.setOrder(managedOrder);
        item.setProductId(pi.productId());
        item.setProductName(pi.productName());
        item.setUnitPrice(pi.catalogPrice());
        item.setAgreedUnitPrice(pi.agreedUnitPrice());
        item.setDiscountAmount(pi.discountAmount());
        item.setQuantity(pi.quantity());
        item.setSubtotal(pi.total());
        item.setCatalogMatched(pi.catalogMatched());
        return item;
    }

    private void reserveConfirmedNotification(Order managedOrder) {
        // The durable notification reservation participates in the order transaction.
        // Its dispatcher sees it only after commit; retries of the same order return above.
        if (deps.sellerOrderNotifications() != null) {
            deps.sellerOrderNotifications().queueConfirmed(managedOrder.getSellerId(), managedOrder.getId());
        }
    }

    private void applyConfirmationEffects(
            Order managedOrder, List<OrderItemPreparationService.StockDemand> stockDemands) {
        if (deps.confirmationEffects() != null) {
            deps.confirmationEffects().onConfirmedOrderCreated(managedOrder, stockDemands);
        }
    }

    private void onOrderCreated(Order managedOrder) {
        deps.orderService().evictDashboardCache(managedOrder.getSellerId());
        deps.orderService().publishOrderEvent(managedOrder, "order.created");
    }
}
