package com.smarttijara.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.smarttijara.common.PhoneNormalizer;
import com.smarttijara.auth.Seller;
import com.smarttijara.auth.SellerRepository;
import com.smarttijara.conversation.Conversation;
import com.smarttijara.conversation.ConversationRepository;
import com.smarttijara.product.Product;
import com.smarttijara.product.ProductRepository;
import com.smarttijara.webhook.EvolutionApiService;
import com.smarttijara.order.OrderDTOs.OrderItemResponse;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

@ExtendWith(MockitoExtension.class)
class OrderServiceTest {

    @Mock
    private OrderRepository orderRepository;

    @Mock
    private OrderItemRepository orderItemRepository;

    @Mock
    private ProductRepository productRepository;

    @Mock
    private SellerRepository sellerRepository;

    @Mock
    private ConversationRepository conversationRepository;

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private EvolutionApiService evolutionApiService;

    private OrderService orderService;

    private final UUID sellerId = UUID.randomUUID();
    private final UUID productId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        orderService = new OrderService(
                orderRepository,
                orderItemRepository,
                productRepository,
                sellerRepository,
                conversationRepository,
                redisTemplate,
                evolutionApiService
        );
    }

    @Test
    void createOrder_success_decrementsStockAndCreatesOrder() {
        Product product = new Product();
        product.setId(productId);
        product.setSellerId(sellerId);
        product.setName("HP Pavilion 15");
        product.setPrice(new BigDecimal("6500.00"));
        product.setStockQuantity(5);

        when(productRepository.findBySellerIdAndId(sellerId, productId)).thenReturn(Optional.of(product));
        when(orderRepository.insertOrderIfAbsent(any(), eq(sellerId), any(), eq("idemp-key-1"),
                eq("Ayoub"), eq("212612345678"), eq("Casablanca"), eq("Boulevard Anfa"),
                eq("MAD"), any(), any(), any(), eq("CONFIRMED"), any(), any()))
                .thenReturn(1);
        when(productRepository.decrementStockAtomically(eq(productId), eq(sellerId), eq(1), any()))
                .thenReturn(1);

        Order savedOrder = new Order();
        savedOrder.setId(UUID.randomUUID());
        savedOrder.setSellerId(sellerId);
        savedOrder.setCustomerName("Ayoub");
        savedOrder.setCustomerPhone("0612345678");
        savedOrder.setShippingCity("Casablanca");
        savedOrder.setShippingAddress("Boulevard Anfa");
        savedOrder.setSubtotalAmount(new BigDecimal("6500.00"));
        savedOrder.setDiscountAmount(BigDecimal.ZERO);
        savedOrder.setTotalAmount(new BigDecimal("6500.00"));
        savedOrder.setStatus(OrderStatus.CONFIRMED);
        savedOrder.setCreatedAt(Instant.now());

        when(orderRepository.findById(any())).thenReturn(Optional.of(savedOrder));

        Seller seller = new Seller();
        seller.setId(sellerId);
        seller.setPersonalPhone("+212600000000");
        when(sellerRepository.findById(sellerId)).thenReturn(Optional.of(seller));

        OrderDTOs.CreateOrderRequest request = new OrderDTOs.CreateOrderRequest(
                sellerId,
                null,
                "idemp-key-1",
                "Ayoub",
                "0612345678",
                "Casablanca",
                "Boulevard Anfa",
                productId,
                "HP Pavilion 15",
                1,
                new BigDecimal("6500.00")
        );

        OrderDTOs.OrderResponse response = orderService.createOrder(request);

        assertThat(response).isNotNull();
        assertThat(response.duplicate()).isFalse();
        assertThat(response.totalAmount()).isEqualByComparingTo("6500.00");

        verify(orderRepository).insertOrderIfAbsent(any(), eq(sellerId), any(), eq("idemp-key-1"),
                eq("Ayoub"), eq("212612345678"), eq("Casablanca"), eq("Boulevard Anfa"),
                eq("MAD"), any(), any(), any(), eq("CONFIRMED"), any(), any());
        verify(productRepository).decrementStockAtomically(eq(productId), eq(sellerId), eq(1), any());
        verify(orderItemRepository).save(any(OrderItem.class));
    }

    @Test
    void createOrder_duplicateRequest_returnsExistingWithoutStockDecrement() {
        Product product = new Product();
        product.setId(productId);
        product.setSellerId(sellerId);
        product.setName("HP Pavilion 15");
        product.setPrice(new BigDecimal("6500.00"));

        when(productRepository.findBySellerIdAndId(sellerId, productId)).thenReturn(Optional.of(product));
        when(orderRepository.insertOrderIfAbsent(any(), eq(sellerId), any(), eq("dup-key"),
                any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(0);

        Order existingOrder = new Order();
        existingOrder.setId(UUID.randomUUID());
        existingOrder.setSellerId(sellerId);
        existingOrder.setIdempotencyKey("dup-key");
        existingOrder.setTotalAmount(new BigDecimal("6500.00"));
        existingOrder.setStatus(OrderStatus.CONFIRMED);
        existingOrder.setCreatedAt(Instant.now());

        when(orderRepository.findBySellerIdAndIdempotencyKey(sellerId, "dup-key"))
                .thenReturn(Optional.of(existingOrder));

        OrderDTOs.CreateOrderRequest request = new OrderDTOs.CreateOrderRequest(
                sellerId,
                null,
                "dup-key",
                "Ayoub",
                "0612345678",
                "Casablanca",
                "Boulevard Anfa",
                productId,
                "HP Pavilion 15",
                1,
                null
        );

        OrderDTOs.OrderResponse response = orderService.createOrder(request);

        assertThat(response.duplicate()).isTrue();
        verify(productRepository, never()).decrementStockAtomically(any(), any(), anyInt(), any());
        verify(orderItemRepository, never()).save(any());
    }

    @Test
    void createOrder_insufficientStock_throwsExceptionAndRollsBack() {
        Product product = new Product();
        product.setId(productId);
        product.setSellerId(sellerId);
        product.setName("MacBook Air");
        product.setPrice(new BigDecimal("12500.00"));

        when(productRepository.findBySellerIdAndId(sellerId, productId)).thenReturn(Optional.of(product));
        when(orderRepository.insertOrderIfAbsent(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(1);
        when(productRepository.decrementStockAtomically(eq(productId), eq(sellerId), eq(1), any()))
                .thenReturn(0); // 0 row updated = out of stock

        OrderDTOs.CreateOrderRequest request = new OrderDTOs.CreateOrderRequest(
                sellerId,
                null,
                "key-out-of-stock",
                "Karim",
                "0611223344",
                "Rabat",
                "Agdal",
                productId,
                "MacBook Air",
                1,
                null
        );

        assertThatThrownBy(() -> orderService.createOrder(request))
                .isInstanceOf(InsufficientStockException.class)
                .hasMessageContaining("Insufficient stock");

        verify(orderItemRepository, never()).save(any());
    }

    @Test
    void createOrder_excessiveDiscount_rejectedWith422() {
        Product product = new Product();
        product.setId(productId);
        product.setSellerId(sellerId);
        product.setName("MacBook Air");
        product.setPrice(new BigDecimal("10000.00"));

        when(productRepository.findBySellerIdAndId(sellerId, productId)).thenReturn(Optional.of(product));

        // Agreed price = 3000.00 (70% discount, exceeds 60% cap)
        OrderDTOs.CreateOrderRequest request = new OrderDTOs.CreateOrderRequest(
                sellerId,
                null,
                "key-discount-fail",
                "Karim",
                "0611223344",
                "Rabat",
                "Agdal",
                productId,
                "MacBook Air",
                1,
                new BigDecimal("3000.00")
        );

        assertThatThrownBy(() -> orderService.createOrder(request))
                .isInstanceOf(DiscountNotAllowedException.class)
                .hasMessageContaining("Discount percentage");

        verify(orderRepository, never()).insertOrderIfAbsent(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void cancelOrder_restocksItems() {
        UUID orderId = UUID.randomUUID();
        Order order = new Order();
        order.setId(orderId);
        order.setSellerId(sellerId);
        order.setStatus(OrderStatus.CONFIRMED);

        when(orderRepository.findBySellerIdAndId(sellerId, orderId)).thenReturn(Optional.of(order));
        when(orderRepository.updateOrderStatusAtomically(eq(orderId), eq(sellerId), eq("CANCELLED"), any()))
                .thenReturn(1);

        OrderItem item = new OrderItem();
        item.setId(UUID.randomUUID());
        item.setProductId(productId);
        item.setQuantity(2);
        when(orderItemRepository.findByOrderId(orderId)).thenReturn(List.of(item));

        OrderDTOs.OrderResponse response = orderService.updateOrderStatus(sellerId, orderId, OrderStatus.CANCELLED);

        assertThat(response.status()).isEqualTo(OrderStatus.CANCELLED);
        verify(productRepository).restockAtomically(eq(productId), eq(sellerId), eq(2), any());
    }

    @Test
    @DisplayName("Cancel ×2 (séquentiel ou parallèle) -> stock recrédité 1×, 2ᵉ appel -> 0 row, pas d'erreur")
    void cancelTwice_restocksExactlyOnce() {
        UUID orderId = UUID.randomUUID();
        Order order = new Order();
        order.setId(orderId);
        order.setSellerId(sellerId);
        order.setStatus(OrderStatus.CONFIRMED);

        OrderItem item = new OrderItem();
        item.setId(UUID.randomUUID());
        item.setProductId(productId);
        item.setQuantity(2);

        when(orderRepository.findBySellerIdAndId(sellerId, orderId)).thenReturn(Optional.of(order));
        // Premier appel: update atomique réussit (1 ligne affectée) -> restock
        when(orderRepository.updateOrderStatusAtomically(eq(orderId), eq(sellerId), eq("CANCELLED"), any()))
                .thenReturn(1);
        when(orderItemRepository.findByOrderId(orderId)).thenReturn(List.of(item));

        OrderDTOs.OrderResponse res1 = orderService.updateOrderStatus(sellerId, orderId, OrderStatus.CANCELLED);
        assertThat(res1.status()).isEqualTo(OrderStatus.CANCELLED);
        verify(productRepository, org.mockito.Mockito.times(1))
                .restockAtomically(eq(productId), eq(sellerId), eq(2), any());

        // Deuxième appel séquentiel: statut déjà CANCELLED -> court-circuit immédiat -> 0 restock supplémentaire
        OrderDTOs.OrderResponse res2 = orderService.updateOrderStatus(sellerId, orderId, OrderStatus.CANCELLED);
        assertThat(res2.status()).isEqualTo(OrderStatus.CANCELLED);

        // Troisième appel (concurrence/race condition): commande lue comme CONFIRMED mais update retourne 0 row (déjà passée) -> 0 restock
        Order concurrentOrder = new Order();
        concurrentOrder.setId(orderId);
        concurrentOrder.setSellerId(sellerId);
        concurrentOrder.setStatus(OrderStatus.CONFIRMED);

        when(orderRepository.findBySellerIdAndId(sellerId, orderId)).thenReturn(Optional.of(concurrentOrder));
        when(orderRepository.updateOrderStatusAtomically(eq(orderId), eq(sellerId), eq("CANCELLED"), any()))
                .thenReturn(0);

        OrderDTOs.OrderResponse res3 = orderService.updateOrderStatus(sellerId, orderId, OrderStatus.CANCELLED);
        assertThat(res3.status()).isEqualTo(OrderStatus.CONFIRMED);

        // Le stock est resté recrédité strictement 1 seule fois
        verify(productRepository, org.mockito.Mockito.times(1))
                .restockAtomically(eq(productId), eq(sellerId), eq(2), any());
    }

    @Test
    void multipleOrdersSameCustomer_recordsBothAndAccumulatesRevenue() {
        String customerPhone = "+212600112233";
        String normalizedPhone = "212600112233";
        UUID hpId = UUID.randomUUID();
        UUID macId = UUID.randomUUID();

        Product hp = new Product();
        hp.setId(hpId);
        hp.setSellerId(sellerId);
        hp.setName("HP Pavilion 15");
        hp.setPrice(new BigDecimal("6500.00"));
        hp.setStockQuantity(12);

        Product mac = new Product();
        mac.setId(macId);
        mac.setSellerId(sellerId);
        mac.setName("MacBook Air");
        mac.setPrice(new BigDecimal("12500.00"));
        mac.setStockQuantity(5);

        when(productRepository.findBySellerIdAndId(sellerId, hpId)).thenReturn(Optional.of(hp));
        when(productRepository.findBySellerIdAndId(sellerId, macId)).thenReturn(Optional.of(mac));

        // 1. First order: HP Pavilion 15 for 6,500 MAD
        when(orderRepository.insertOrderIfAbsent(any(), eq(sellerId), any(), eq("idemp-hp-1"),
                eq("Client WhatsApp"), eq(normalizedPhone), eq("Casablanca"), eq("Gauthier"),
                eq("MAD"), any(), any(), any(), eq("CONFIRMED"), any(), any()))
                .thenReturn(1);
        when(productRepository.decrementStockAtomically(eq(hpId), eq(sellerId), eq(1), any()))
                .thenReturn(1);

        Order hpOrder = new Order();
        hpOrder.setId(UUID.randomUUID());
        hpOrder.setSellerId(sellerId);
        hpOrder.setCustomerPhone(normalizedPhone);
        hpOrder.setCustomerName("Client WhatsApp");
        hpOrder.setTotalAmount(new BigDecimal("6500.00"));
        hpOrder.setStatus(OrderStatus.CONFIRMED);
        hpOrder.setCreatedAt(Instant.now());

        // 2. Second order: MacBook Air for 12,500 MAD
        when(orderRepository.insertOrderIfAbsent(any(), eq(sellerId), any(), eq("idemp-mac-2"),
                eq("Client WhatsApp"), eq(normalizedPhone), eq("Casablanca"), eq("Gauthier"),
                eq("MAD"), any(), any(), any(), eq("CONFIRMED"), any(), any()))
                .thenReturn(1);
        when(productRepository.decrementStockAtomically(eq(macId), eq(sellerId), eq(1), any()))
                .thenReturn(1);

        Order macOrder = new Order();
        macOrder.setId(UUID.randomUUID());
        macOrder.setSellerId(sellerId);
        macOrder.setCustomerPhone(normalizedPhone);
        macOrder.setCustomerName("Client WhatsApp");
        macOrder.setTotalAmount(new BigDecimal("12500.00"));
        macOrder.setStatus(OrderStatus.CONFIRMED);
        macOrder.setCreatedAt(Instant.now());

        when(orderRepository.findById(any())).thenReturn(Optional.of(hpOrder), Optional.of(macOrder));

        Seller seller = new Seller();
        seller.setId(sellerId);
        seller.setPersonalPhone("+212600000000");
        when(sellerRepository.findById(sellerId)).thenReturn(Optional.of(seller));

        // Execute Order 1: HP Pavilion 15
        OrderDTOs.CreateOrderRequest req1 = new OrderDTOs.CreateOrderRequest(
                sellerId, null, "idemp-hp-1", "Client WhatsApp", customerPhone,
                "Casablanca", "Gauthier", hpId, "HP Pavilion 15", 1, new BigDecimal("6500.00")
        );
        OrderDTOs.OrderResponse res1 = orderService.createOrder(req1);

        // Execute Order 2: MacBook Air
        OrderDTOs.CreateOrderRequest req2 = new OrderDTOs.CreateOrderRequest(
                sellerId, null, "idemp-mac-2", "Client WhatsApp", customerPhone,
                "Casablanca", "Gauthier", macId, "MacBook Air", 1, new BigDecimal("12500.00")
        );
        OrderDTOs.OrderResponse res2 = orderService.createOrder(req2);

        // Verify individual orders
        assertThat(res1.totalAmount()).isEqualByComparingTo("6500.00");
        assertThat(res2.totalAmount()).isEqualByComparingTo("12500.00");
        verify(productRepository).decrementStockAtomically(eq(hpId), eq(sellerId), eq(1), any());
        verify(productRepository).decrementStockAtomically(eq(macId), eq(sellerId), eq(1), any());

        // Verify Customer Orders List returns BOTH orders
        when(orderRepository.findBySellerIdAndCustomerPhoneOrderByCreatedAtDesc(sellerId, normalizedPhone))
                .thenReturn(List.of(macOrder, hpOrder));

        List<OrderDTOs.OrderResponse> customerOrders = orderService.listCustomerOrders(sellerId, customerPhone);
        assertThat(customerOrders).hasSize(2);

        BigDecimal totalRevenue = customerOrders.stream()
                .map(OrderDTOs.OrderResponse::totalAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        // REAL REVENUE IS 19,000 MAD
        assertThat(totalRevenue).isEqualByComparingTo("19000.00");
    }

    @Test
    void listCustomerOrders_crossTenantPhone_returnsNotFound404() {
        String crossTenantPhone = "+212699999999";
        String normalizedPhone = "212699999999";
        when(conversationRepository.findBySellerIdAndCustomerPhone(sellerId, normalizedPhone))
                .thenReturn(Optional.empty());
        when(orderRepository.findBySellerIdAndCustomerPhoneOrderByCreatedAtDesc(sellerId, normalizedPhone))
                .thenReturn(List.of());

        assertThatThrownBy(() -> orderService.listCustomerOrders(sellerId, crossTenantPhone))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> {
                    ResponseStatusException rse = (ResponseStatusException) ex;
                    assertThat(rse.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
                });
    }

    @Test
    void listCustomerOrders_existingCustomerWithoutOrders_returnsEmptyList200() {
        String ownCustomerPhone = "+212611111111";
        String normalizedPhone = "212611111111";
        Conversation conv = new Conversation();
        conv.setSellerId(sellerId);
        conv.setCustomerPhone(normalizedPhone);

        when(conversationRepository.findBySellerIdAndCustomerPhone(sellerId, normalizedPhone))
                .thenReturn(Optional.of(conv));
        when(orderRepository.findBySellerIdAndCustomerPhoneOrderByCreatedAtDesc(sellerId, normalizedPhone))
                .thenReturn(List.of());

        List<OrderDTOs.OrderResponse> result = orderService.listCustomerOrders(sellerId, ownCustomerPhone);
        assertThat(result).isEmpty();
    }

    @Test
    void listCustomerOrders_withConversationIdAndPhone_callsFindOrdersByConversationOrPhone() {
        UUID conversationId = UUID.randomUUID();
        String deliveryPhone = "0612345678";
        String normalizedPhone = "212612345678";

        Order order = new Order();
        order.setId(UUID.randomUUID());
        order.setSellerId(sellerId);
        order.setConversationId(conversationId);
        order.setCustomerPhone(normalizedPhone);
        order.setTotalAmount(new BigDecimal("6500.00"));
        order.setStatus(OrderStatus.CONFIRMED);
        order.setCreatedAt(Instant.now());

        when(orderRepository.findOrdersByConversationOrPhone(sellerId, conversationId, normalizedPhone))
                .thenReturn(List.of(order));

        List<OrderDTOs.OrderResponse> result = orderService.listCustomerOrders(sellerId, conversationId, deliveryPhone);

        assertThat(result).hasSize(1);
        assertThat(result.get(0).conversationId()).isEqualTo(conversationId);
        assertThat(result.get(0).customerPhone()).isEqualTo(normalizedPhone);
        verify(orderRepository).findOrdersByConversationOrPhone(sellerId, conversationId, normalizedPhone);
    }

    @Test
    void createOrder_resolvesConversationIdFromWhatsappPhoneWhenNull() {
        UUID conversationId = UUID.randomUUID();
        String whatsappPhone = "212658957078";
        String deliveryPhone = "0612345678";

        Conversation conv = new Conversation();
        conv.setId(conversationId);
        conv.setSellerId(sellerId);
        conv.setCustomerPhone(whatsappPhone);

        when(conversationRepository.findBySellerIdAndCustomerPhone(sellerId, whatsappPhone))
                .thenReturn(Optional.of(conv));

        UUID productId = UUID.randomUUID();
        Product product = new Product();
        product.setId(productId);
        product.setName("HP Pavilion 15");
        product.setPrice(new BigDecimal("6500.00"));
        product.setStockQuantity(10);
        when(productRepository.findBySellerIdAndId(sellerId, productId)).thenReturn(Optional.of(product));
        when(productRepository.decrementStockAtomically(eq(productId), eq(sellerId), eq(1), any())).thenReturn(1);
        when(orderRepository.insertOrderIfAbsent(any(), eq(sellerId), eq(conversationId), any(), any(), eq("212612345678"), any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(1);

        Order saved = new Order();
        saved.setId(UUID.randomUUID());
        saved.setSellerId(sellerId);
        saved.setConversationId(conversationId);
        saved.setCustomerPhone(deliveryPhone);
        saved.setTotalAmount(new BigDecimal("6500.00"));
        saved.setStatus(OrderStatus.CONFIRMED);
        saved.setCreatedAt(Instant.now());
        when(orderRepository.findById(any())).thenReturn(Optional.of(saved));

        Seller seller = new Seller();
        seller.setId(sellerId);
        seller.setPersonalPhone("+212600000000");
        when(sellerRepository.findById(sellerId)).thenReturn(Optional.of(seller));

        OrderDTOs.CreateOrderRequest req = new OrderDTOs.CreateOrderRequest(
                sellerId, null, "idemp-wa-phone-resolve", "Kamal", deliveryPhone, whatsappPhone,
                "Rabat", "Agdal", productId, "HP Pavilion 15", 1, new BigDecimal("6500.00")
        );

        OrderDTOs.OrderResponse resp = orderService.createOrder(req);

        assertThat(resp.conversationId()).isEqualTo(conversationId);
        verify(orderRepository).insertOrderIfAbsent(
                any(), eq(sellerId), eq(conversationId), any(), any(), eq("212612345678"), any(), any(), any(), any(), any(), any(), any(), any(), any()
        );
    }

    @Test
    void createOrder_sanitizesAndNormalizesMessyPhoneNumber() {
        UUID productId = UUID.randomUUID();
        Product product = new Product();
        product.setId(productId);
        product.setSellerId(sellerId);
        product.setName("HP Pavilion 15");
        product.setPrice(new BigDecimal("6500.00"));
        product.setStockQuantity(5);

        when(productRepository.findBySellerIdAndId(sellerId, productId)).thenReturn(Optional.of(product));
        when(orderRepository.insertOrderIfAbsent(any(), eq(sellerId), any(), eq("idemp-messy-phone"),
                eq("Ayoub"), eq("212678901234"), eq("Casablanca"), eq("Boulevard Anfa"),
                eq("MAD"), any(), any(), any(), eq("CONFIRMED"), any(), any()))
                .thenReturn(1);
        when(productRepository.decrementStockAtomically(eq(productId), eq(sellerId), eq(1), any()))
                .thenReturn(1);

        Order savedOrder = new Order();
        savedOrder.setId(UUID.randomUUID());
        savedOrder.setSellerId(sellerId);
        savedOrder.setCustomerName("Ayoub");
        savedOrder.setCustomerPhone("212678901234");
        savedOrder.setShippingCity("Casablanca");
        savedOrder.setShippingAddress("Boulevard Anfa");
        savedOrder.setSubtotalAmount(new BigDecimal("6500.00"));
        savedOrder.setDiscountAmount(BigDecimal.ZERO);
        savedOrder.setTotalAmount(new BigDecimal("6500.00"));
        savedOrder.setStatus(OrderStatus.CONFIRMED);
        savedOrder.setCreatedAt(Instant.now());
        when(orderRepository.findById(any())).thenReturn(Optional.of(savedOrder));

        Seller seller = new Seller();
        seller.setId(sellerId);
        seller.setPersonalPhone("+212600000000");
        when(sellerRepository.findById(sellerId)).thenReturn(Optional.of(seller));

        // Raw Moroccan messy phone with dashes and spaces: 06-78 90 12 34
        OrderDTOs.CreateOrderRequest request = new OrderDTOs.CreateOrderRequest(
                sellerId,
                null,
                "idemp-messy-phone",
                "Ayoub",
                "06-78 90 12 34",
                "Casablanca",
                "Boulevard Anfa",
                productId,
                "HP Pavilion 15",
                1,
                new BigDecimal("6500.00")
        );

        OrderDTOs.OrderResponse response = orderService.createOrder(request);

        assertThat(response).isNotNull();
        verify(orderRepository).insertOrderIfAbsent(any(), eq(sellerId), any(), eq("idemp-messy-phone"),
                eq("Ayoub"), eq("212678901234"), eq("Casablanca"), eq("Boulevard Anfa"),
                eq("MAD"), any(), any(), any(), eq("CONFIRMED"), any(), any());
    }

    @Test
    void createOrder_activeExistingOrderForSameProduct_returnsDuplicateWithoutStockDecrement() {
        Product product = new Product();
        product.setId(productId);
        product.setSellerId(sellerId);
        product.setName("MacBook Air M4");
        product.setPrice(new BigDecimal("12500.00"));
        product.setStockQuantity(10);

        when(productRepository.findBySellerIdAndId(sellerId, productId)).thenReturn(Optional.of(product));

        UUID convId = UUID.randomUUID();
        Order existingActiveOrder = new Order();
        existingActiveOrder.setId(UUID.randomUUID());
        existingActiveOrder.setSellerId(sellerId);
        existingActiveOrder.setConversationId(convId);
        existingActiveOrder.setCustomerName("Youssef");
        existingActiveOrder.setCustomerPhone("212678901234");
        existingActiveOrder.setTotalAmount(new BigDecimal("12500.00"));
        existingActiveOrder.setStatus(OrderStatus.CONFIRMED);

        OrderItem existingItem = new OrderItem();
        existingItem.setOrder(existingActiveOrder);
        existingItem.setProductId(productId);
        existingItem.setProductName("MacBook Air M4");
        existingItem.setQuantity(1);
        existingActiveOrder.setItems(List.of(existingItem));

        when(orderRepository.findActiveOrdersForConversation(eq(sellerId), eq(convId), eq("212678901234"), any()))
                .thenReturn(List.of(existingActiveOrder));

        OrderDTOs.CreateOrderRequest request = new OrderDTOs.CreateOrderRequest(
                sellerId,
                convId,
                "new-message-idemp-key-2",
                "Youssef",
                "0678901234",
                "Oued Zem",
                "Hay El Wahda",
                productId,
                "MacBook Air M4",
                1,
                new BigDecimal("12500.00")
        );

        OrderDTOs.OrderResponse response = orderService.createOrder(request);

        assertThat(response).isNotNull();
        assertThat(response.duplicate()).isTrue();
        assertThat(response.id()).isEqualTo(existingActiveOrder.getId());
        verify(orderRepository, never()).insertOrderIfAbsent(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any());
        verify(productRepository, never()).decrementStockAtomically(any(), any(), anyInt(), any());
    }

    @Test
    void createOrder_invalidQuantity_throwsIllegalArgumentException() {
        OrderDTOs.CreateOrderRequest invalidZero = new OrderDTOs.CreateOrderRequest(
                sellerId, null, "key-0", "Ayoub", "0612345678", "Casa", "Anfa", productId, "HP Pavilion 15", 0, new BigDecimal("6500.00")
        );
        assertThatThrownBy(() -> orderService.createOrder(invalidZero))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Quantity must be between 1 and 99");

        OrderDTOs.CreateOrderRequest invalidExcess = new OrderDTOs.CreateOrderRequest(
                sellerId, null, "key-100", "Ayoub", "0612345678", "Casa", "Anfa", productId, "HP Pavilion 15", 100, new BigDecimal("6500.00")
        );
        assertThatThrownBy(() -> orderService.createOrder(invalidExcess))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Quantity must be between 1 and 99");
    }

    @Test
    void updateOrderStatus_crossTenantOrderId_returnsNotFound404() {
        UUID crossTenantOrderId = UUID.randomUUID();
        when(orderRepository.findBySellerIdAndId(sellerId, crossTenantOrderId))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> orderService.updateOrderStatus(sellerId, crossTenantOrderId, OrderStatus.SHIPPED))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> {
                    ResponseStatusException rse = (ResponseStatusException) ex;
                    assertThat(rse.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
                });
    }

    @Test
    void repurchaseAllowedWhenPreviousOrderIsDelivered() {
        UUID productId = UUID.randomUUID();
        UUID convId = UUID.randomUUID();

        Product product = new Product();
        product.setId(productId);
        product.setSellerId(sellerId);
        product.setName("MacBook Air M4");
        product.setPrice(new BigDecimal("12500.00"));
        when(productRepository.findBySellerIdAndId(sellerId, productId)).thenReturn(Optional.of(product));

        // When finding active orders (excluding DELIVERED, CANCELLED, SHIPPED), none are found
        when(orderRepository.findActiveOrdersForConversation(eq(sellerId), eq(convId), eq("212678901234"), any()))
                .thenReturn(List.of());

        when(orderRepository.insertOrderIfAbsent(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(1);
        when(productRepository.decrementStockAtomically(eq(productId), eq(sellerId), eq(1), any()))
                .thenReturn(1);

        Order newOrder = new Order();
        newOrder.setId(UUID.randomUUID());
        newOrder.setSellerId(sellerId);
        newOrder.setConversationId(convId);
        newOrder.setCustomerName("Youssef");
        newOrder.setCustomerPhone("212678901234");
        newOrder.setTotalAmount(new BigDecimal("12500.00"));
        newOrder.setStatus(OrderStatus.CONFIRMED);

        when(orderRepository.findById(any())).thenReturn(Optional.of(newOrder));
        when(orderItemRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        OrderDTOs.CreateOrderRequest request = new OrderDTOs.CreateOrderRequest(
                sellerId,
                convId,
                "repeat-purchase-after-delivery",
                "Youssef",
                "0678901234",
                "Oued Zem",
                "Hay El Wahda",
                productId,
                "MacBook Air M4",
                1,
                new BigDecimal("12500.00")
        );

        OrderDTOs.OrderResponse response = orderService.createOrder(request);

        assertThat(response.duplicate()).isFalse();
        verify(orderRepository).insertOrderIfAbsent(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void orderAmendmentQuantityMismatchSendsWhatsAppAlertAndReturnsExistingQty() {
        UUID productId = UUID.randomUUID();
        UUID convId = UUID.randomUUID();

        Product product = new Product();
        product.setId(productId);
        product.setSellerId(sellerId);
        product.setName("HP Pavilion 15");
        product.setPrice(new BigDecimal("6500.00"));
        when(productRepository.findBySellerIdAndId(sellerId, productId)).thenReturn(Optional.of(product));

        Order existingOrder = new Order();
        existingOrder.setId(UUID.randomUUID());
        existingOrder.setSellerId(sellerId);
        existingOrder.setConversationId(convId);
        existingOrder.setCustomerName("Fatima");
        existingOrder.setCustomerPhone("212658957078");
        existingOrder.setShippingCity("Casablanca");
        existingOrder.setTotalAmount(new BigDecimal("13000.00"));
        existingOrder.setStatus(OrderStatus.CONFIRMED);

        OrderItem item = new OrderItem();
        item.setOrder(existingOrder);
        item.setProductId(productId);
        item.setProductName("HP Pavilion 15");
        item.setQuantity(2);
        existingOrder.setItems(List.of(item));

        when(orderRepository.findActiveOrdersForConversation(eq(sellerId), eq(convId), eq("212658957078"), any()))
                .thenReturn(List.of(existingOrder));

        Seller seller = new Seller();
        seller.setId(sellerId);
        seller.setPersonalPhone("212600000000");
        when(sellerRepository.findById(sellerId)).thenReturn(Optional.of(seller));

        // Customer sends request for 3 pieces (qty mismatch with existing 2)
        OrderDTOs.CreateOrderRequest request = new OrderDTOs.CreateOrderRequest(
                sellerId,
                convId,
                "amendment-key-1",
                "Fatima",
                "0658957078",
                "Casablanca",
                "Maarif",
                productId,
                "HP Pavilion 15",
                3,
                new BigDecimal("6500.00")
        );

        OrderDTOs.OrderResponse response = orderService.createOrder(request);

        assertThat(response.duplicate()).isTrue();
        assertThat(response.existingQuantity()).isEqualTo(2);
        verify(evolutionApiService).sendTextMessage(eq(sellerId), eq("212600000000"), contains("طلب تعديل كمية طلبيّة"));
    }

    @Test
    void biDiFormattingAssertions() {
        String formattedOrder = PhoneNormalizer.formatOrderNumberDisplay("CMD-000003");
        assertThat(formattedOrder).isEqualTo("\u200E#CMD-000003\u200E");

        String formattedPhone = PhoneNormalizer.toLocalMoroccanDisplay("212678901234");
        assertThat(formattedPhone).isEqualTo("\u200E0678901234\u200E");
    }

    @Test
    void migrationSqlFileContainsExpectedProtections() throws java.io.IOException {
        try (var is = getClass().getResourceAsStream("/db/migration/V26__cleanup_legacy_duplicate_orders.sql")) {
            assertThat(is).isNotNull();
            String sql = new String(is.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertThat(sql).contains("tmp_cancelled_duplicates");
            assertThat(sql).contains("LEGACY_DUPLICATE_SUPPRESSION");
            assertThat(sql).contains("regexp_replace(trim(p.name), '\\s+', ' ', 'g')");
            assertThat(sql).contains("DO $$");
        }
    }

    @Test
    void multiItemCartOrder_createsSingleOrder_withAllItemsAndCorrectTotals() {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        UUID p3 = UUID.randomUUID();
        UUID p4 = UUID.randomUUID();
        UUID p5 = UUID.randomUUID();

        Product prod1 = new Product(); prod1.setId(p1); prod1.setSellerId(sellerId); prod1.setName("AMD Ryzen 5 5600X"); prod1.setPrice(new BigDecimal("1850.00")); prod1.setStockQuantity(7);
        Product prod2 = new Product(); prod2.setId(p2); prod2.setSellerId(sellerId); prod2.setName("MSI RTX 3060 Ventus 2X"); prod2.setPrice(new BigDecimal("3600.00")); prod2.setStockQuantity(4);
        Product prod3 = new Product(); prod3.setId(p3); prod3.setSellerId(sellerId); prod3.setName("Corsair RAM 16GB"); prod3.setPrice(new BigDecimal("550.00")); prod3.setStockQuantity(15);
        Product prod4 = new Product(); prod4.setId(p4); prod4.setSellerId(sellerId); prod4.setName("Samsung 980 1TB SSD"); prod4.setPrice(new BigDecimal("850.00")); prod4.setStockQuantity(20);
        Product prod5 = new Product(); prod5.setId(p5); prod5.setSellerId(sellerId); prod5.setName("Corsair 4000D Case"); prod5.setPrice(new BigDecimal("1100.00")); prod5.setStockQuantity(6);

        when(productRepository.findBySellerIdAndId(sellerId, p1)).thenReturn(Optional.of(prod1));
        when(productRepository.findBySellerIdAndId(sellerId, p2)).thenReturn(Optional.of(prod2));
        when(productRepository.findBySellerIdAndId(sellerId, p3)).thenReturn(Optional.of(prod3));
        when(productRepository.findBySellerIdAndId(sellerId, p4)).thenReturn(Optional.of(prod4));
        when(productRepository.findBySellerIdAndId(sellerId, p5)).thenReturn(Optional.of(prod5));

        when(orderRepository.insertOrderIfAbsent(any(), eq(sellerId), any(), eq("pc-build-cart-1"),
                eq("Radouane"), eq("212670112233"), eq("Tangier"), eq("Mesnana"),
                eq("MAD"), any(), any(), any(),
                eq("CONFIRMED"), any(), any()))
                .thenReturn(1);

        when(productRepository.decrementStockAtomically(eq(p1), eq(sellerId), eq(1), any())).thenReturn(1);
        when(productRepository.decrementStockAtomically(eq(p2), eq(sellerId), eq(1), any())).thenReturn(1);
        when(productRepository.decrementStockAtomically(eq(p3), eq(sellerId), eq(1), any())).thenReturn(1);
        when(productRepository.decrementStockAtomically(eq(p4), eq(sellerId), eq(1), any())).thenReturn(1);
        when(productRepository.decrementStockAtomically(eq(p5), eq(sellerId), eq(1), any())).thenReturn(1);

        Order savedOrder = new Order();
        savedOrder.setId(UUID.randomUUID());
        savedOrder.setSellerId(sellerId);
        savedOrder.setCustomerName("Radouane");
        savedOrder.setCustomerPhone("212670112233");
        savedOrder.setShippingCity("Tangier");
        savedOrder.setShippingAddress("Mesnana");
        savedOrder.setSubtotalAmount(new BigDecimal("7950.00"));
        savedOrder.setDiscountAmount(BigDecimal.ZERO);
        savedOrder.setTotalAmount(new BigDecimal("7950.00"));
        savedOrder.setStatus(OrderStatus.CONFIRMED);

        when(orderRepository.findById(any())).thenReturn(Optional.of(savedOrder));
        when(orderItemRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        OrderDTOs.CreateOrderRequest request = new OrderDTOs.CreateOrderRequest(
                sellerId,
                null,
                "pc-build-cart-1",
                "Radouane",
                "0670112233",
                null,
                "Tangier",
                "Mesnana",
                null,
                null,
                null,
                null,
                List.of(
                        new OrderDTOs.OrderItemRequest(p1, "AMD Ryzen 5 5600X", 1, new BigDecimal("1850.00")),
                        new OrderDTOs.OrderItemRequest(p2, "MSI RTX 3060 Ventus 2X", 1, new BigDecimal("3600.00")),
                        new OrderDTOs.OrderItemRequest(p3, "Corsair RAM 16GB", 1, new BigDecimal("550.00")),
                        new OrderDTOs.OrderItemRequest(p4, "Samsung 980 1TB SSD", 1, new BigDecimal("850.00")),
                        new OrderDTOs.OrderItemRequest(p5, "Corsair 4000D Case", 1, new BigDecimal("1100.00"))
                )
        );

        OrderDTOs.OrderResponse response = orderService.createOrder(request);

        assertThat(response).isNotNull();
        assertThat(response.duplicate()).isFalse();
        assertThat(response.totalAmount()).isEqualTo(new BigDecimal("7950.00"));
        assertThat(response.items()).hasSize(5);
        verify(productRepository).decrementStockAtomically(eq(p1), eq(sellerId), eq(1), any());
        verify(productRepository).decrementStockAtomically(eq(p2), eq(sellerId), eq(1), any());
        verify(productRepository).decrementStockAtomically(eq(p3), eq(sellerId), eq(1), any());
        verify(productRepository).decrementStockAtomically(eq(p4), eq(sellerId), eq(1), any());
        verify(productRepository).decrementStockAtomically(eq(p5), eq(sellerId), eq(1), any());
    }

    @Test
    void atomicRollbackOnStockout_rollsBackEntireTransactionAndThrowsInsufficientStock() {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();

        Product prod1 = new Product(); prod1.setId(p1); prod1.setSellerId(sellerId); prod1.setName("Ryzen 5"); prod1.setPrice(new BigDecimal("1850.00")); prod1.setStockQuantity(5);
        Product prod2 = new Product(); prod2.setId(p2); prod2.setSellerId(sellerId); prod2.setName("RTX 3060"); prod2.setPrice(new BigDecimal("3600.00")); prod2.setStockQuantity(0);

        when(productRepository.findBySellerIdAndId(sellerId, p1)).thenReturn(Optional.of(prod1));
        when(productRepository.findBySellerIdAndId(sellerId, p2)).thenReturn(Optional.of(prod2));

        when(orderRepository.insertOrderIfAbsent(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(1);
        when(productRepository.decrementStockAtomically(eq(p1), eq(sellerId), eq(1), any())).thenReturn(1);
        when(productRepository.decrementStockAtomically(eq(p2), eq(sellerId), eq(1), any())).thenReturn(0);

        OrderDTOs.CreateOrderRequest request = new OrderDTOs.CreateOrderRequest(
                sellerId, null, "pc-stockout-1", "Radouane", "0670112233", null, "Tangier", "Mesnana", null, null, null, null,
                List.of(
                        new OrderDTOs.OrderItemRequest(p1, "Ryzen 5", 1, new BigDecimal("1850.00")),
                        new OrderDTOs.OrderItemRequest(p2, "RTX 3060", 1, new BigDecimal("3600.00"))
                )
        );

        assertThatThrownBy(() -> orderService.createOrder(request))
                .isInstanceOf(InsufficientStockException.class)
                .satisfies(ex -> {
                    InsufficientStockException ise = (InsufficientStockException) ex;
                    assertThat(ise.getErrorCode()).isEqualTo(OrderDTOs.OrderErrorCode.INSUFFICIENT_STOCK);
                    assertThat(ise.getFailedProductName()).isEqualTo("RTX 3060");
                });

        verify(orderItemRepository, never()).save(any());
    }

    @Test
    void uncatalogedProduct_createsItemWithCatalogMatchedFalseAndNotifies() {
        UUID p1 = UUID.randomUUID();
        Product prod1 = new Product(); prod1.setId(p1); prod1.setSellerId(sellerId); prod1.setName("Ryzen 5"); prod1.setPrice(new BigDecimal("1850.00")); prod1.setStockQuantity(5);
        when(productRepository.findBySellerIdAndId(sellerId, p1)).thenReturn(Optional.of(prod1));

        when(productRepository.findFirstBySellerIdAndNameIgnoreCase(sellerId, "Custom Mousepad RGB")).thenReturn(Optional.empty());

        when(orderRepository.insertOrderIfAbsent(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(1);
        when(productRepository.decrementStockAtomically(eq(p1), eq(sellerId), eq(1), any())).thenReturn(1);

        Order savedOrder = new Order();
        savedOrder.setId(UUID.randomUUID());
        savedOrder.setSellerId(sellerId);
        savedOrder.setCustomerName("Radouane");
        savedOrder.setCustomerPhone("212670112233");
        savedOrder.setSubtotalAmount(new BigDecimal("2050.00"));
        savedOrder.setDiscountAmount(BigDecimal.ZERO);
        savedOrder.setTotalAmount(new BigDecimal("2050.00"));
        savedOrder.setStatus(OrderStatus.CONFIRMED);

        when(orderRepository.findById(any())).thenReturn(Optional.of(savedOrder));
        when(orderItemRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        OrderDTOs.CreateOrderRequest request = new OrderDTOs.CreateOrderRequest(
                sellerId, null, "uncataloged-test-key", "Radouane", "0670112233", null, "Tangier", "Mesnana", null, null, null, null,
                List.of(
                        new OrderDTOs.OrderItemRequest(p1, "Ryzen 5", 1, new BigDecimal("1850.00")),
                        new OrderDTOs.OrderItemRequest(null, "Custom Mousepad RGB", 1, new BigDecimal("200.00"))
                )
        );

        OrderDTOs.OrderResponse response = orderService.createOrder(request);

        assertThat(response).isNotNull();
        assertThat(response.items()).hasSize(2);
        OrderItemResponse uncataloged = response.items().stream()
                .filter(i -> i.productName().equals("Custom Mousepad RGB"))
                .findFirst().orElseThrow();
        assertThat(uncataloged.catalogMatched()).isFalse();
    }

    @Test
    void partialCartOverlap_createsOnlyNonOverlappingItems() {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();

        Product prod1 = new Product(); prod1.setId(p1); prod1.setSellerId(sellerId); prod1.setName("Ryzen 5"); prod1.setPrice(new BigDecimal("1850.00")); prod1.setStockQuantity(5);
        Product prod2 = new Product(); prod2.setId(p2); prod2.setSellerId(sellerId); prod2.setName("RTX 3060"); prod2.setPrice(new BigDecimal("3600.00")); prod2.setStockQuantity(4);
        when(productRepository.findBySellerIdAndId(sellerId, p1)).thenReturn(Optional.of(prod1));
        when(productRepository.findBySellerIdAndId(sellerId, p2)).thenReturn(Optional.of(prod2));

        Order existingOrder = new Order();
        existingOrder.setId(UUID.randomUUID());
        existingOrder.setSellerId(sellerId);
        existingOrder.setCustomerPhone("212670112233");
        existingOrder.setStatus(OrderStatus.CONFIRMED);

        OrderItem existingItem = new OrderItem();
        existingItem.setOrder(existingOrder);
        existingItem.setProductId(p1);
        existingItem.setProductName("Ryzen 5");
        existingItem.setQuantity(1);
        existingOrder.setItems(List.of(existingItem));

        when(orderRepository.findActiveOrdersForConversation(eq(sellerId), any(), eq("212670112233"), any()))
                .thenReturn(List.of(existingOrder));

        when(orderRepository.insertOrderIfAbsent(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(1);
        when(productRepository.decrementStockAtomically(eq(p2), eq(sellerId), eq(1), any())).thenReturn(1);

        Order newOrder = new Order();
        newOrder.setId(UUID.randomUUID());
        newOrder.setSellerId(sellerId);
        newOrder.setCustomerPhone("212670112233");
        newOrder.setStatus(OrderStatus.CONFIRMED);
        newOrder.setTotalAmount(new BigDecimal("3600.00"));

        when(orderRepository.findById(any())).thenReturn(Optional.of(newOrder));
        when(orderItemRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        OrderDTOs.CreateOrderRequest request = new OrderDTOs.CreateOrderRequest(
                sellerId, null, "partial-overlap-key", "Radouane", "0670112233", null, "Tangier", "Mesnana", null, null, null, null,
                List.of(
                        new OrderDTOs.OrderItemRequest(p1, "Ryzen 5", 1, new BigDecimal("1850.00")),
                        new OrderDTOs.OrderItemRequest(p2, "RTX 3060", 1, new BigDecimal("3600.00"))
                )
        );

        OrderDTOs.OrderResponse response = orderService.createOrder(request);

        assertThat(response).isNotNull();
        verify(productRepository, never()).decrementStockAtomically(eq(p1), any(), anyInt(), any());
        verify(productRepository).decrementStockAtomically(eq(p2), eq(sellerId), eq(1), any());
        assertThat(response.items()).hasSize(1);
        assertThat(response.items().get(0).productName()).isEqualTo("RTX 3060");
    }

    @Test
    void lockTimeout_throwsOrderServiceExceptionWithLockTimeoutCode() {
        org.springframework.data.redis.core.ValueOperations<String, String> valOps = org.mockito.Mockito.mock(org.springframework.data.redis.core.ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valOps);
        when(valOps.setIfAbsent(any(), any(), any(java.time.Duration.class))).thenReturn(false);

        OrderDTOs.CreateOrderRequest request = new OrderDTOs.CreateOrderRequest(
                sellerId, null, "lock-timeout-key", "Ayoub", "0612345678", "Casa", "Anfa", productId, "Product A", 1, new BigDecimal("100.00")
        );

        assertThatThrownBy(() -> orderService.createOrder(request))
                .isInstanceOf(OrderServiceException.class)
                .satisfies(ex -> {
                    OrderServiceException ose = (OrderServiceException) ex;
                    assertThat(ose.getErrorCode()).isEqualTo(OrderDTOs.OrderErrorCode.LOCK_TIMEOUT);
                });
    }
}

