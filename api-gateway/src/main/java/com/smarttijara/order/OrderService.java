package com.smarttijara.order;

import com.smarttijara.auth.Seller;
import com.smarttijara.auth.SellerRepository;
import com.smarttijara.common.LogSanitizer;
import com.smarttijara.common.PhoneNormalizer;
import com.smarttijara.conversation.Conversation;
import com.smarttijara.conversation.ConversationRepository;
import com.smarttijara.product.Product;
import com.smarttijara.product.ProductRepository;
import com.smarttijara.webhook.EvolutionApiService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

import com.fasterxml.jackson.databind.ObjectMapper;
import static com.smarttijara.conversation.ConversationStreamConstants.PUB_CHANNEL_PREFIX;

@Slf4j
@Service
public class OrderService {

    public static final String DASHBOARD_OVERVIEW_CACHE_KEY_PREFIX = "smarttijara:dashboard:overview:v5:";
    private static final BigDecimal MAX_DISCOUNT_PERCENTAGE = new BigDecimal("0.15"); // Canonical policy: ai-service discount regression tests

    private static final Set<OrderStatus> EXCLUDED_ACTIVE_STATUSES = Set.of(
            OrderStatus.CANCELLED,
            OrderStatus.DELIVERED,
            OrderStatus.SHIPPED
    );

    private static final Map<OrderStatus, Set<OrderStatus>> ALLOWED_TRANSITIONS = Map.of(
            OrderStatus.CONFIRMED, Set.of(OrderStatus.SHIPPED, OrderStatus.DELIVERED, OrderStatus.CANCELLED),
            OrderStatus.SHIPPED, Set.of(OrderStatus.DELIVERED),
            OrderStatus.DELIVERED, Set.of(),
            OrderStatus.CANCELLED, Set.of()
    );

    private static final RedisScript<Long> UNLOCK_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class
    );

    private final OrderRepository orderRepository;
    private final OrderItemRepository orderItemRepository;
    private final ProductRepository productRepository;
    private final SellerRepository sellerRepository;
    private final ConversationRepository conversationRepository;
    private final StringRedisTemplate redisTemplate;
    private final EvolutionApiService evolutionApiService;
    private final org.springframework.transaction.PlatformTransactionManager transactionManager;
    private final ObjectMapper objectMapper;
    private org.springframework.transaction.support.TransactionTemplate transactionTemplate;

    @Autowired
    public OrderService(
            OrderRepository orderRepository,
            OrderItemRepository orderItemRepository,
            ProductRepository productRepository,
            SellerRepository sellerRepository,
            ConversationRepository conversationRepository,
            StringRedisTemplate redisTemplate,
            EvolutionApiService evolutionApiService,
            org.springframework.transaction.PlatformTransactionManager transactionManager,
            ObjectMapper objectMapper
    ) {
        this.orderRepository = orderRepository;
        this.orderItemRepository = orderItemRepository;
        this.productRepository = productRepository;
        this.sellerRepository = sellerRepository;
        this.conversationRepository = conversationRepository;
        this.redisTemplate = redisTemplate;
        this.evolutionApiService = evolutionApiService;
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
            org.springframework.transaction.PlatformTransactionManager transactionManager
    ) {
        this(orderRepository, orderItemRepository, productRepository, sellerRepository, conversationRepository, redisTemplate, evolutionApiService, transactionManager, new ObjectMapper());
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
        this(orderRepository, orderItemRepository, productRepository, sellerRepository, conversationRepository, redisTemplate, evolutionApiService, null, new ObjectMapper());
    }

    private <T> T executeInTransaction(java.util.function.Supplier<T> action) {
        if (transactionTemplate == null && transactionManager != null) {
            transactionTemplate = new org.springframework.transaction.support.TransactionTemplate(transactionManager);
        }
        if (transactionTemplate != null) {
            return transactionTemplate.execute(status -> action.get());
        }
        return action.get();
    }

    public record PreparedItem(
            Product product,
            UUID productId,
            String productName,
            int quantity,
            BigDecimal catalogPrice,
            BigDecimal agreedUnitPrice,
            BigDecimal discountAmount,
            BigDecimal subtotal,
            BigDecimal total,
            boolean catalogMatched
    ) {}

    public OrderDTOs.OrderResponse createOrder(OrderDTOs.CreateOrderRequest req) {
        log.info("Processing order creation for sellerId={} idempotencyKey={}",
                req.sellerId(), req.idempotencyKey());

        boolean aiOrder = "AI".equalsIgnoreCase(req.source());
        if (aiOrder && req.conversationId() == null) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "conversationId is required for AI-created orders");
        }

        if (req.conversationId() != null) {
            conversationRepository.findBySellerIdAndId(req.sellerId(), req.conversationId())
                    .orElseThrow(() -> new ResponseStatusException(
                            HttpStatus.NOT_FOUND, "Conversation not found for the current seller"));
        }

        List<OrderDTOs.OrderItemRequest> rawItems = req.getEffectiveItems();
        if (rawItems == null || rawItems.isEmpty()) {
            throw new IllegalArgumentException("At least one order item is required");
        }

        List<PreparedItem> preparedItems = new ArrayList<>();
        BigDecimal orderSubtotal = BigDecimal.ZERO;
        BigDecimal orderDiscount = BigDecimal.ZERO;
        BigDecimal orderTotal = BigDecimal.ZERO;

        for (OrderDTOs.OrderItemRequest itemReq : rawItems) {
            int quantity = itemReq.quantity() != null ? itemReq.quantity() : 1;
            if (quantity < 1 || quantity > 99) {
                throw new IllegalArgumentException("Quantity must be between 1 and 99, got: " + quantity);
            }

            Product product = null;
            if (itemReq.productId() != null) {
                product = productRepository.findBySellerIdAndId(req.sellerId(), itemReq.productId()).orElse(null);
            }
            if (product == null && StringUtils.hasText(itemReq.productName())) {
                product = productRepository.findFirstBySellerIdAndNameIgnoreCase(req.sellerId(), itemReq.productName().trim()).orElse(null);
            }

            boolean catalogMatched = (product != null);
            UUID productId = product != null ? product.getId() : itemReq.productId();
            String productName = product != null ? product.getName() : itemReq.productName().trim();

            if (aiOrder && !catalogMatched) {
                log.warn("AI order rejected: item '{}' not matched in catalog for sellerId={}", itemReq.productName(), req.sellerId());
                throw new UncatalogedItemException("AI order contains uncataloged product: " + productName, productName);
            }

            BigDecimal catalogPrice;
            BigDecimal agreedUnitPrice;
            BigDecimal unitDiscount;
            BigDecimal itemDiscount;

            if (catalogMatched) {
                catalogPrice = product.getPrice();
                agreedUnitPrice = itemReq.agreedUnitPrice() != null ? itemReq.agreedUnitPrice() : catalogPrice;
                if (agreedUnitPrice.compareTo(catalogPrice) > 0) {
                    throw new IllegalArgumentException("Agreed unit price cannot exceed catalog price (" + catalogPrice + " MAD) for product: " + productName);
                }
                unitDiscount = catalogPrice.subtract(agreedUnitPrice);
                if (catalogPrice.compareTo(BigDecimal.ZERO) > 0) {
                    BigDecimal discountPct = unitDiscount.divide(catalogPrice, 4, RoundingMode.HALF_UP);
                    if (unitDiscount.compareTo(catalogPrice.multiply(MAX_DISCOUNT_PERCENTAGE)) > 0) {
                        log.warn("Order rejected: discount {}% exceeds seller cap {}% for sellerId={}",
                                discountPct.multiply(BigDecimal.valueOf(100)),
                                MAX_DISCOUNT_PERCENTAGE.multiply(BigDecimal.valueOf(100)),
                                req.sellerId());
                        throw new DiscountNotAllowedException(
                                String.format("Discount percentage (%s%%) exceeds maximum permitted threshold (%s%%)",
                                        discountPct.multiply(BigDecimal.valueOf(100)).stripTrailingZeros().toPlainString(),
                                        MAX_DISCOUNT_PERCENTAGE.multiply(BigDecimal.valueOf(100)).stripTrailingZeros().toPlainString())
                        );
                    }
                }
                itemDiscount = unitDiscount.multiply(BigDecimal.valueOf(quantity));
            } else {
                catalogPrice = itemReq.agreedUnitPrice() != null ? itemReq.agreedUnitPrice() : BigDecimal.ZERO;
                agreedUnitPrice = catalogPrice;
                unitDiscount = BigDecimal.ZERO;
                itemDiscount = BigDecimal.ZERO;
            }

            BigDecimal itemSubtotal = catalogPrice.multiply(BigDecimal.valueOf(quantity));
            BigDecimal itemTotal = itemSubtotal.subtract(itemDiscount);

            orderSubtotal = orderSubtotal.add(itemSubtotal);
            orderDiscount = orderDiscount.add(itemDiscount);
            orderTotal = orderTotal.add(itemTotal);

            preparedItems.add(new PreparedItem(
                    product,
                    productId,
                    productName,
                    quantity,
                    catalogPrice,
                    agreedUnitPrice,
                    itemDiscount,
                    itemSubtotal,
                    itemTotal,
                    catalogMatched
            ));
        }

        // Delivery contact belongs to this order. Buyer identity comes only from the seller-scoped conversation above.
        String deliveryPhone = PhoneNormalizer.normalizeMoroccan(req.deliveryPhone());
        UUID conversationId = req.conversationId();

        // Concurrency Guard: Distributed lock outside transaction to protect Hikari pool
        String lockTarget = conversationId != null ? conversationId.toString() : "request:" + req.idempotencyKey();
        String lockKey = "smarttijara:order:lock:" + req.sellerId() + ":" + lockTarget;
        String lockToken = UUID.randomUUID().toString();
        boolean lockAcquired = false;

        if (redisTemplate != null && StringUtils.hasText(lockTarget)) {
            int attempts = 0;
            int maxAttempts = 15; // 15 x 100ms = 1.5s total wait
            while (attempts < maxAttempts) {
                try {
                    Boolean acquired = redisTemplate.opsForValue().setIfAbsent(lockKey, lockToken, Duration.ofSeconds(10));
                    if (Boolean.TRUE.equals(acquired)) {
                        lockAcquired = true;
                        break;
                    }
                    attempts++;
                    Thread.sleep(100);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (Exception e) {
                    log.warn("Redis distributed lock check failed: {}", e.getMessage());
                    break; // fallback gracefully if Redis is unavailable
                }
            }
            if (!lockAcquired && attempts >= maxAttempts) {
                log.warn("Order creation lock timeout for sellerId={} target={}", req.sellerId(), lockTarget);
                throw new OrderServiceException(OrderDTOs.OrderErrorCode.LOCK_TIMEOUT,
                        "An order is currently being processed for this customer. Please retry in a moment.");
            }
        }

        try {
            final UUID finalConversationId = conversationId;
            final List<PreparedItem> finalPreparedItems = preparedItems;
            final BigDecimal finalSubtotal = orderSubtotal;
            final BigDecimal finalDiscount = orderDiscount;
            final BigDecimal finalTotal = orderTotal;
            return executeInTransaction(() -> doCreateOrderUnderLock(
                    req, finalPreparedItems, finalSubtotal, finalDiscount, finalTotal,
                    deliveryPhone, finalConversationId
            ));
        } finally {
            if (lockAcquired && redisTemplate != null) {
                try {
                    redisTemplate.execute(UNLOCK_SCRIPT, List.of(lockKey), lockToken);
                } catch (Exception e) {
                    log.warn("Failed to release order creation lock {}: {}", lockKey, e.getMessage());
                }
            }
        }
    }

    private OrderDTOs.OrderResponse doCreateOrderUnderLock(
            OrderDTOs.CreateOrderRequest req,
            List<PreparedItem> preparedItems,
            BigDecimal orderSubtotal,
            BigDecimal orderDiscount,
            BigDecimal orderTotal,
            String deliveryPhone,
            UUID conversationId
    ) {
        // STEP 1 (Anti-TOCTOU): Idempotent Reservation via INSERT ON CONFLICT DO NOTHING
        UUID orderId = UUID.randomUUID();
        Instant now = Instant.now();

        int inserted = orderRepository.insertOrderIfAbsent(
                orderId,
                req.sellerId(),
                conversationId,
                req.idempotencyKey(),
                req.deliveryName(),
                deliveryPhone,
                req.shippingCity(),
                req.shippingAddress(),
                "MAD",
                orderSubtotal,
                orderDiscount,
                orderTotal,
                OrderStatus.CONFIRMED.name(),
                now,
                now
        );

        if (inserted == 0) {
            log.info("Duplicate order detected for sellerId={} key={}. Returning existing order without side-effects.",
                    req.sellerId(), req.idempotencyKey());
            Order existing = orderRepository.findBySellerIdAndIdempotencyKey(req.sellerId(), req.idempotencyKey())
                    .orElseThrow(() -> new IllegalStateException("Order should exist upon idempotency conflict"));
            return OrderDTOs.OrderResponse.fromEntity(existing, true);
        }

        // STEP 2: Atomic NULL-safe Stock Decrement (All-or-Nothing inside Transaction)
        for (PreparedItem pi : preparedItems) {
            if (pi.catalogMatched() && pi.productId() != null) {
                int stockDecremented = productRepository.decrementStockAtomically(
                        pi.productId(),
                        req.sellerId(),
                        pi.quantity(),
                        now
                );

                if (stockDecremented == 0) {
                    log.warn("Insufficient stock for product id={} name={} requestedQty={}",
                            pi.productId(), pi.productName(), pi.quantity());
                    Product currentProd = productRepository.findBySellerIdAndId(req.sellerId(), pi.productId()).orElse(null);
                    int availableStock = currentProd != null && currentProd.getStockQuantity() != null ? currentProd.getStockQuantity() : 0;
                    throw new InsufficientStockException(
                            "Insufficient stock for product: " + pi.productName(),
                            pi.productName(),
                            availableStock
                    );
                }
            }
        }

        // STEP 3: Persist Order Items
        Order managedOrder = orderRepository.findById(orderId)
                .orElseThrow(() -> new IllegalStateException("Newly inserted order must be retrievable"));

        for (PreparedItem pi : preparedItems) {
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
            orderItemRepository.save(item);
            managedOrder.getItems().add(item);
        }

        // STEP 4: After-Commit Hooks
        final Order finalOrder = managedOrder;
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    evictDashboardCache(req.sellerId());
                    publishOrderCreatedEvent(finalOrder);
                    notifySellerWhatsApp(finalOrder);
                }
            });
        } else {
            evictDashboardCache(req.sellerId());
            publishOrderCreatedEvent(finalOrder);
            notifySellerWhatsApp(finalOrder);
        }

        log.info("Order successfully created orderId={} orderNumber={} totalAmount={} MAD itemsCount={}",
                managedOrder.getId(), managedOrder.formattedOrderNumber(), managedOrder.getTotalAmount(), preparedItems.size());

        return OrderDTOs.OrderResponse.fromEntity(managedOrder, false);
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

        List<Order> orders = orderRepository.findBySellerIdAndConversationIdOrderByCreatedAtDesc(
                sellerId, customer.getId());

        return orders.stream()
                .map(o -> OrderDTOs.OrderResponse.fromEntity(o, false))
                .toList();
    }

    @Transactional
    public OrderDTOs.OrderResponse updateOrderStatus(UUID sellerId, UUID orderId, OrderStatus newStatus, String cancellationReason) {
        Order order = orderRepository.lockBySellerIdAndId(sellerId, orderId)
                .orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.NOT_FOUND, "Order not found with id: " + orderId));

        // 1. Same-state idempotency check: executes before transition validation and before all side effects
        if (order.getStatus() == newStatus) {
            return OrderDTOs.OrderResponse.fromEntity(order, false);
        }

        // 2. Validate state machine transition
        Set<OrderStatus> allowed = ALLOWED_TRANSITIONS.getOrDefault(order.getStatus(), Set.of());
        if (!allowed.contains(newStatus)) {
            log.warn("Invalid order status transition for order id={} ({}): current={}, requested={}",
                    order.getId(), order.formattedOrderNumber(), order.getStatus(), newStatus);
            throw new OrderServiceException(
                    OrderDTOs.OrderErrorCode.INVALID_ORDER_STATUS_TRANSITION,
                    String.format("Cannot transition order %s from %s to %s",
                            order.formattedOrderNumber(), order.getStatus(), newStatus)
            );
        }

        // 3. Validate cancellationReason length (<= 100 characters)
        if (cancellationReason != null && cancellationReason.trim().length() > 100) {
            throw new IllegalArgumentException("cancellationReason must not exceed 100 characters");
        }

        Instant now = Instant.now();
        order.setStatus(newStatus);
        order.setUpdatedAt(now);

        // 4. Side effects: restock and persist cancellation reason only on successful transition to CANCELLED
        if (newStatus == OrderStatus.CANCELLED) {
            String normalizedReason = org.springframework.util.StringUtils.hasText(cancellationReason)
                    ? cancellationReason.trim()
                    : null;
            order.setCancelReason(normalizedReason);

            log.info("Restocking items for cancelled order id={} orderNumber={}", order.getId(), order.formattedOrderNumber());
            List<OrderItem> items = orderItemRepository.findByOrderId(order.getId());
            for (OrderItem item : items.stream().sorted(java.util.Comparator.comparing(i -> String.valueOf(i.getProductId()))).toList()) {
                if (item.getProductId() != null) {
                    productRepository.restockAtomically(
                            item.getProductId(),
                            sellerId,
                            item.getQuantity(),
                            now
                    );
                }
            }
        }

        final Order finalUpdatedOrder = order;
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    evictDashboardCache(sellerId);
                    publishOrderEvent(finalUpdatedOrder, "order.updated");
                }
            });
        } else {
            evictDashboardCache(sellerId);
            publishOrderEvent(finalUpdatedOrder, "order.updated");
        }

        return OrderDTOs.OrderResponse.fromEntity(order, false);
    }

    @Transactional
    public OrderDTOs.OrderResponse updateOrderStatus(UUID sellerId, UUID orderId, OrderStatus newStatus) {
        return updateOrderStatus(sellerId, orderId, newStatus, null);
    }

    void evictDashboardCache(UUID sellerId) {
        if (redisTemplate != null && sellerId != null) {
            try {
                String cacheKey = DASHBOARD_OVERVIEW_CACHE_KEY_PREFIX + sellerId;
                redisTemplate.delete(cacheKey);
                log.info("Evicted dashboard cache for sellerId={}", sellerId);
            } catch (Exception e) {
                log.warn("Failed to evict dashboard cache for sellerId={}: {}", sellerId, e.getMessage());
            }
        }
    }

    private void publishOrderCreatedEvent(Order order) {
        publishOrderEvent(order, "order.created");
    }

    void publishOrderEvent(Order order, String eventType) {
        if (redisTemplate == null || order == null || order.getSellerId() == null) {
            return;
        }
        try {
            Map<String, Object> payload = Map.of(
                    "type", eventType,
                    "orderId", order.getId().toString(),
                    "orderNumber", order.formattedOrderNumber(),
                    "totalAmount", order.getTotalAmount(),
                    "status", order.getStatus().name()
            );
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

    @Transactional(readOnly = true)
    public List<OrderDTOs.OrderResponse> listActiveCustomerOrders(UUID sellerId, UUID conversationId) {
        Conversation conversation = conversationRepository.findBySellerIdAndId(sellerId, conversationId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Conversation not found for the current seller"));
        List<Order> orders = orderRepository.findActiveOrdersForCustomer(
                sellerId, conversationId, EXCLUDED_ACTIVE_STATUSES);
        return orders.stream()
                .map(o -> OrderDTOs.OrderResponse.fromEntity(o, false))
                .toList();
    }

    private void notifySellerWhatsApp(Order order) {
        try {
            Seller seller = sellerRepository.findById(order.getSellerId()).orElse(null);
            if (seller == null || !StringUtils.hasText(seller.getPersonalPhone())) {
                return;
            }

            String phone = seller.getPersonalPhone();
            String phoneDisplay = PhoneNormalizer.toLocalMoroccanDisplay(order.getDeliveryPhone());
            String orderNumDisplay = PhoneNormalizer.formatOrderNumberDisplay(order.formattedOrderNumber());
            String discountText = order.getDiscountAmount().compareTo(BigDecimal.ZERO) > 0
                    ? String.format("\n🏷️ *إجمالي التخفيض:* %s MAD", order.getDiscountAmount())
                    : "";

            StringBuilder itemsList = new StringBuilder();
            int idx = 1;
            List<OrderItem> items = order.getItems() != null ? order.getItems() : List.of();
            for (OrderItem it : items) {
                String warning = Boolean.FALSE.equals(it.getCatalogMatched()) ? " ⚠️ _[خارج الكتالوج — أكّد السعر]_" : "";
                itemsList.append(String.format("%d️⃣ %s (الكمية: %d) — %s MAD%s\n",
                        idx++,
                        it.getProductName(),
                        it.getQuantity(),
                        it.getSubtotal(),
                        warning
                ));
            }

            String message = String.format(
                    "🎉 *طلب جديد: %s* 🎉\n\n👤 *الزبون:* %s\n📞 *الهاتف:* %s\n📍 *المدينة:* %s\n🏠 *العنوان:* %s\n\n📦 *المنتجات المطلوبة (%d):*\n%s\n💰 *المبلغ الصافي الإجمالي:* %s MAD%s",
                    orderNumDisplay,
                    order.getDeliveryName() != null ? order.getDeliveryName() : "زبون",
                    phoneDisplay,
                    order.getShippingCity() != null ? order.getShippingCity() : "غير محدد",
                    order.getShippingAddress() != null ? order.getShippingAddress() : "غير محدد",
                    items.size(),
                    itemsList.toString().trim(),
                    order.getTotalAmount(),
                    discountText
            );

            evolutionApiService.sendTextMessage(seller.getId(), phone, message);
            log.info("Sent WhatsApp notification for order {} to seller {}",
                    order.formattedOrderNumber(), LogSanitizer.maskPhone(phone));
        } catch (Exception e) {
            log.error("Failed to send WhatsApp notification for order id={}", order.getId(), e);
        }
    }
}
