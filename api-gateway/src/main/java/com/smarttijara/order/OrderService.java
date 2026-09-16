package com.smarttijara.order;

import com.smarttijara.auth.Seller;
import com.smarttijara.auth.SellerRepository;
import com.smarttijara.common.LogSanitizer;
import com.smarttijara.common.PhoneNormalizer;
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
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.StringUtils;

@Slf4j
@Service
public class OrderService {

    public static final String DASHBOARD_OVERVIEW_CACHE_KEY_PREFIX = "smarttijara:dashboard:overview:v4:";
    private static final BigDecimal MAX_DISCOUNT_PERCENTAGE = new BigDecimal("0.60"); // 60% max discount

    private static final Set<OrderStatus> EXCLUDED_ACTIVE_STATUSES = Set.of(
            OrderStatus.CANCELLED,
            OrderStatus.DELIVERED,
            OrderStatus.SHIPPED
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
            org.springframework.transaction.PlatformTransactionManager transactionManager
    ) {
        this.orderRepository = orderRepository;
        this.orderItemRepository = orderItemRepository;
        this.productRepository = productRepository;
        this.sellerRepository = sellerRepository;
        this.conversationRepository = conversationRepository;
        this.redisTemplate = redisTemplate;
        this.evolutionApiService = evolutionApiService;
        this.transactionManager = transactionManager;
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
        this(orderRepository, orderItemRepository, productRepository, sellerRepository, conversationRepository, redisTemplate, evolutionApiService, null);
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

    private String normalizeItemName(String name) {
        if (name == null) return "";
        return name.trim().toLowerCase().replaceAll("\\s+", " ");
    }

    public OrderDTOs.OrderResponse createOrder(OrderDTOs.CreateOrderRequest req) {
        log.info("Processing order creation for sellerId={} idempotencyKey={}",
                req.sellerId(), req.idempotencyKey());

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
                    if (discountPct.compareTo(MAX_DISCOUNT_PERCENTAGE) > 0) {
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

        // Resolve Customer & Conversation (Canonical E.164 for storage & queries)
        String customerPhone = PhoneNormalizer.normalizeMoroccan(req.customerPhone());
        String whatsappPhone = PhoneNormalizer.normalizeMoroccan(req.whatsappPhone());

        UUID conversationId = req.conversationId();
        if (conversationId == null) {
            if (StringUtils.hasText(whatsappPhone)) {
                conversationId = conversationRepository.findBySellerIdAndCustomerPhone(req.sellerId(), whatsappPhone)
                        .map(com.smarttijara.conversation.Conversation::getId)
                        .orElse(null);
            }
            if (conversationId == null && StringUtils.hasText(customerPhone)) {
                conversationId = conversationRepository.findBySellerIdAndCustomerPhone(req.sellerId(), customerPhone)
                        .map(com.smarttijara.conversation.Conversation::getId)
                        .orElse(null);
            }
        }

        // Concurrency Guard: Distributed lock outside transaction to protect Hikari pool
        String lockTarget = conversationId != null ? conversationId.toString() : customerPhone;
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
                    customerPhone, whatsappPhone, finalConversationId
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
            String customerPhone,
            String whatsappPhone,
            UUID conversationId
    ) {
        // State-Based Deduplication (Pure state, NO time window)
        List<Order> activeOrders = orderRepository.findActiveOrdersForConversation(req.sellerId(), conversationId, customerPhone, EXCLUDED_ACTIVE_STATUSES);
        if (activeOrders != null && !activeOrders.isEmpty()) {
            Order existing = activeOrders.get(0);
            Map<String, Integer> existingItemQty = new HashMap<>();
            Map<String, String> existingItemNames = new HashMap<>();
            if (existing.getItems() != null) {
                for (OrderItem oi : existing.getItems()) {
                    String key = oi.getProductId() != null
                            ? oi.getProductId().toString().toLowerCase()
                            : normalizeItemName(oi.getProductName());
                    existingItemQty.merge(key, oi.getQuantity(), Integer::sum);
                    existingItemNames.put(key, oi.getProductName());
                }
            }

            Map<String, Integer> incomingItemQty = new HashMap<>();
            for (PreparedItem pi : preparedItems) {
                String key = pi.productId() != null
                        ? pi.productId().toString().toLowerCase()
                        : normalizeItemName(pi.productName());
                incomingItemQty.merge(key, pi.quantity(), Integer::sum);
            }

            // Case 1: Exact match (same items and same quantities)
            if (!existingItemQty.isEmpty() && existingItemQty.equals(incomingItemQty)) {
                log.warn("Duplicate order suppressed by state check: existing orderId={} orderNumber={} matches cart contents",
                        existing.getId(), existing.formattedOrderNumber());
                Integer existingQty = existingItemQty.values().size() == 1 ? existingItemQty.values().iterator().next() : null;
                return OrderDTOs.OrderResponse.fromEntity(
                        existing,
                        true,
                        existing.formattedOrderNumber(),
                        existingQty,
                        false
                );
            }

            // Case 2: Quantity amendment on existing items
            boolean allIncomingExistInPrevious = !incomingItemQty.isEmpty() &&
                    incomingItemQty.keySet().stream().allMatch(existingItemQty::containsKey);

            if (allIncomingExistInPrevious) {
                boolean anyQtyDifferent = false;
                boolean amendmentNotified = false;
                Integer lastExistingQty = null;

                for (Map.Entry<String, Integer> entry : incomingItemQty.entrySet()) {
                    String itemKey = entry.getKey();
                    int requestedQty = entry.getValue();
                    int existingQty = existingItemQty.getOrDefault(itemKey, requestedQty);

                    if (existingQty != requestedQty) {
                        anyQtyDifferent = true;
                        lastExistingQty = existingQty;
                        String itemName = existingItemNames.getOrDefault(itemKey, itemKey);
                        String amendmentNotifKey = "smarttijara:amendment:notif:" + existing.getId() + ":" + itemKey + ":" + requestedQty;

                        boolean canNotify = true;
                        if (redisTemplate != null) {
                            try {
                                canNotify = !Boolean.TRUE.equals(redisTemplate.hasKey(amendmentNotifKey));
                            } catch (Exception e) {
                                log.warn("Failed to check amendment rate-limit key: {}", e.getMessage());
                            }
                        }

                        if (canNotify) {
                            try {
                                notifySellerAmendmentWhatsApp(existing, itemName, existingQty, requestedQty);
                                if (redisTemplate != null) {
                                    try {
                                        redisTemplate.opsForValue().set(amendmentNotifKey, "1", Duration.ofHours(24));
                                    } catch (Exception re) {
                                        log.warn("Failed to set amendment rate-limit key: {}", re.getMessage());
                                    }
                                }
                                amendmentNotified = true;
                            } catch (Exception e) {
                                log.warn("Failed to send WhatsApp amendment alert for order {}: {}", existing.formattedOrderNumber(), e.getMessage());
                            }
                        }
                    }
                }

                if (anyQtyDifferent) {
                    return OrderDTOs.OrderResponse.fromEntity(
                            existing,
                            true,
                            existing.formattedOrderNumber(),
                            lastExistingQty,
                            amendmentNotified
                    );
                }
            }

            // Case 3: Partial overlap ({A} in existing with same qty, incoming has {A + B})
            List<PreparedItem> nonOverlapping = new ArrayList<>();
            for (PreparedItem pi : preparedItems) {
                String key = pi.productId() != null
                        ? pi.productId().toString().toLowerCase()
                        : normalizeItemName(pi.productName());
                if (existingItemQty.containsKey(key) && existingItemQty.get(key) == pi.quantity()) {
                    log.info("Excluding already ordered item {} (qty {}) from new partial order", pi.productName(), pi.quantity());
                } else {
                    nonOverlapping.add(pi);
                }
            }

            if (!nonOverlapping.isEmpty() && nonOverlapping.size() < preparedItems.size()) {
                log.info("Partial cart overlap detected: creating order for {} non-overlapping items only as addition to {}",
                        nonOverlapping.size(), existing.formattedOrderNumber());
                preparedItems = nonOverlapping;
                orderSubtotal = preparedItems.stream().map(PreparedItem::subtotal).reduce(BigDecimal.ZERO, BigDecimal::add);
                orderDiscount = preparedItems.stream().map(PreparedItem::discountAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
                orderTotal = preparedItems.stream().map(PreparedItem::total).reduce(BigDecimal.ZERO, BigDecimal::add);
            }
        }

        // STEP 1 (Anti-TOCTOU): Idempotent Reservation via INSERT ON CONFLICT DO NOTHING
        UUID orderId = UUID.randomUUID();
        Instant now = Instant.now();

        int inserted = orderRepository.insertOrderIfAbsent(
                orderId,
                req.sellerId(),
                conversationId,
                req.idempotencyKey(),
                req.customerName(),
                customerPhone,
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
                    notifySellerWhatsApp(finalOrder);
                }
            });
        } else {
            evictDashboardCache(req.sellerId());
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
    public List<OrderDTOs.OrderResponse> listCustomerOrders(UUID sellerId, UUID conversationId, String customerPhone) {
        String cleanPhone = StringUtils.hasText(customerPhone)
                ? PhoneNormalizer.normalizeMoroccan(customerPhone)
                : null;
        if (conversationId == null && cleanPhone == null) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST, "Either conversationId or phone is required");
        }

        List<Order> orders;
        if (conversationId != null && cleanPhone != null) {
            orders = orderRepository.findOrdersByConversationOrPhone(sellerId, conversationId, cleanPhone);
        } else if (conversationId != null) {
            orders = orderRepository.findBySellerIdAndConversationIdOrderByCreatedAtDesc(sellerId, conversationId);
        } else {
            boolean conversationExists = conversationRepository.findBySellerIdAndCustomerPhone(sellerId, cleanPhone).isPresent();
            orders = orderRepository.findBySellerIdAndCustomerPhoneOrderByCreatedAtDesc(sellerId, cleanPhone);
            if (!conversationExists && orders.isEmpty()) {
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.NOT_FOUND, "Customer not found for phone: " + cleanPhone);
            }
        }

        return orders.stream()
                .map(o -> OrderDTOs.OrderResponse.fromEntity(o, false))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<OrderDTOs.OrderResponse> listCustomerOrders(UUID sellerId, String customerPhone) {
        return listCustomerOrders(sellerId, null, customerPhone);
    }

    @Transactional
    public OrderDTOs.OrderResponse updateOrderStatus(UUID sellerId, UUID orderId, OrderStatus newStatus) {
        Order order = orderRepository.findBySellerIdAndId(sellerId, orderId)
                .orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.NOT_FOUND, "Order not found with id: " + orderId));

        if (order.getStatus() == newStatus) {
            return OrderDTOs.OrderResponse.fromEntity(order, false);
        }

        Instant now = Instant.now();
        int updatedRows = orderRepository.updateOrderStatusAtomically(orderId, sellerId, newStatus.name(), now);
        if (updatedRows == 0) {
            // Already updated or cancelled concurrently by another request
            Order refreshed = orderRepository.findBySellerIdAndId(sellerId, orderId).orElse(order);
            return OrderDTOs.OrderResponse.fromEntity(refreshed, false);
        }

        order.setStatus(newStatus);
        order.setUpdatedAt(now);

        // Restock on CANCELLED strictly if this transaction made the transition (updatedRows == 1)
        if (newStatus == OrderStatus.CANCELLED) {
            log.info("Restocking items for cancelled order id={} orderNumber={}", order.getId(), order.formattedOrderNumber());
            List<OrderItem> items = orderItemRepository.findByOrderId(order.getId());
            for (OrderItem item : items) {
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

        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    evictDashboardCache(sellerId);
                }
            });
        } else {
            evictDashboardCache(sellerId);
        }

        return OrderDTOs.OrderResponse.fromEntity(order, false);
    }

    private void evictDashboardCache(UUID sellerId) {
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

    @Transactional(readOnly = true)
    public List<OrderDTOs.OrderResponse> listActiveCustomerOrders(UUID sellerId, UUID conversationId, String customerPhone) {
        String cleanPhone = StringUtils.hasText(customerPhone)
                ? PhoneNormalizer.normalizeMoroccan(customerPhone)
                : null;
        List<Order> orders = orderRepository.findActiveOrdersForConversation(sellerId, conversationId, cleanPhone, EXCLUDED_ACTIVE_STATUSES);
        return orders.stream()
                .map(o -> OrderDTOs.OrderResponse.fromEntity(o, false))
                .toList();
    }

    public void notifySellerAmendmentWhatsApp(Order order, String productName, int existingQty, int requestedQty) {
        try {
            Seller seller = sellerRepository.findById(order.getSellerId()).orElse(null);
            if (seller == null || !StringUtils.hasText(seller.getPersonalPhone())) {
                log.warn("Skipping WhatsApp amendment alert: seller or seller phone missing for order={}", order.formattedOrderNumber());
                return;
            }

            String phone = seller.getPersonalPhone();
            String orderNumDisplay = PhoneNormalizer.formatOrderNumberDisplay(order.formattedOrderNumber());
            String customerPhoneDisplay = PhoneNormalizer.toLocalMoroccanDisplay(order.getCustomerPhone());

            String message = String.format(
                    "⚠️ *طلب تعديل كمية طلبيّة (%s)!* ⚠️\n\n👤 *الزبون:* %s\n📞 *الهاتف:* %s\n📦 *المنتج:* %s\n📊 *الكمية الأصلية المسجلة:* %d\n🔄 *الكمية الجديدة المطلوبة:* %d\n📍 *المدينة:* %s\n🏠 *العنوان:* %s\n\n_الرجاء التواصل مع الزبون لتأكيد التعديل قبل شحن الطلبية._",
                    orderNumDisplay,
                    order.getCustomerName() != null ? order.getCustomerName() : "زبون",
                    customerPhoneDisplay,
                    productName,
                    existingQty,
                    requestedQty,
                    order.getShippingCity() != null ? order.getShippingCity() : "غير محدد",
                    order.getShippingAddress() != null ? order.getShippingAddress() : "غير محدد"
            );

            evolutionApiService.sendTextMessage(seller.getId(), phone, message);
            log.info("Sent WhatsApp amendment alert for order {} to seller {}",
                    order.formattedOrderNumber(), LogSanitizer.maskPhone(phone));
        } catch (Exception e) {
            log.error("Failed to send WhatsApp amendment alert for order id={}", order.getId(), e);
            throw e;
        }
    }

    private void notifySellerWhatsApp(Order order) {
        try {
            Seller seller = sellerRepository.findById(order.getSellerId()).orElse(null);
            if (seller == null || !StringUtils.hasText(seller.getPersonalPhone())) {
                return;
            }

            String phone = seller.getPersonalPhone();
            String phoneDisplay = PhoneNormalizer.toLocalMoroccanDisplay(order.getCustomerPhone());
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
                    order.getCustomerName() != null ? order.getCustomerName() : "زبون",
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
