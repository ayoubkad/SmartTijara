package com.smarttijara.order;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.smarttijara.auth.SellerRepository;
import com.smarttijara.conversation.Conversation;
import com.smarttijara.conversation.ConversationRepository;
import com.smarttijara.conversation.ConversationService;
import com.smarttijara.product.Product;
import com.smarttijara.product.ProductRepository;
import com.smarttijara.webhook.EvolutionApiService;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class OrderAiCommitEligibilityTest {
    final OrderRepository orders = mock(OrderRepository.class);
    final OrderItemRepository lines = mock(OrderItemRepository.class);
    final ProductRepository products = mock(ProductRepository.class);
    final ConversationRepository conversations = mock(ConversationRepository.class);
    final SellerOrderNotificationService notifications = mock(SellerOrderNotificationService.class);
    final UUID seller = UUID.randomUUID(), conversation = UUID.randomUUID(), productId = UUID.randomUUID();
    Conversation locked;
    OrderService service;

    @BeforeEach void prepare() {
        service = service(null);
        Conversation initial = new Conversation(); initial.setSellerId(seller); initial.setId(conversation);
        when(conversations.findBySellerIdAndId(seller,conversation)).thenReturn(Optional.of(initial));
        locked = new Conversation(); locked.setSellerId(seller); locked.setId(conversation);
        when(conversations.lockBySellerIdAndId(seller,conversation)).thenAnswer(invocation -> Optional.of(locked));
        Product product = new Product(); product.setId(productId); product.setSellerId(seller);
        product.setName("Synthetic item"); product.setPrice(BigDecimal.TEN); product.setStockQuantity(5);
        when(products.findBySellerIdAndId(seller,productId)).thenReturn(Optional.of(product));
    }
    OrderService service(StringRedisTemplate redis) {
        var service = new OrderService(orders,lines,products,mock(SellerRepository.class),conversations,redis,mock(EvolutionApiService.class));
        WhatsAppPurchaseService whatsAppPurchases = mock(WhatsAppPurchaseService.class);
        when(whatsAppPurchases.authorize(any())).thenAnswer(invocation -> invocation.getArgument(0));
        service.setWhatsAppPurchases(whatsAppPurchases);
        service.setSellerOrderNotifications(notifications); return service;
    }
    OrderDTOs.CreateOrderRequest request(String source,Long epoch) {
        return new OrderDTOs.CreateOrderRequest(seller,conversation,"synthetic-commit-key","Synthetic buyer","0612345678",null,
                "Rabat","Synthetic address",null,null,null,null,List.of(new OrderDTOs.OrderItemRequest(productId,"Synthetic item",1)),
                source,null,null,null,epoch);
    }
    Order receipt() {
        Order order = new Order(); order.setId(UUID.randomUUID()); order.setSellerId(seller); order.setConversationId(conversation);
        order.setStatus(OrderStatus.CONFIRMED); order.setSubtotalAmount(BigDecimal.TEN); order.setDiscountAmount(BigDecimal.ZERO);
        order.setTotalAmount(BigDecimal.TEN); order.setCreatedAt(Instant.now()); return order;
    }
    void allowCommit() {
        when(orders.insertOrderIfAbsent(any(),any(),any(),any(),any(),any(),any(),any(),any(),any(),any(),any(),any(),any(),any())).thenReturn(1);
        when(products.decrementStockAtomically(eq(productId),eq(seller),eq(1),any())).thenReturn(1);
        when(orders.findById(any())).thenReturn(Optional.of(receipt()));
    }
    void noBusinessWrites() {
        verify(orders,never()).insertOrderIfAbsent(any(),any(),any(),any(),any(),any(),any(),any(),any(),any(),any(),any(),any(),any(),any());
        verify(products,never()).decrementStockAtomically(any(),any(),anyInt(),any());
        verifyNoInteractions(lines,notifications);
    }
    void rejected(Long epoch) {
        assertThatThrownBy(() -> service.createOrder(request("AI",epoch))).isInstanceOfSatisfying(ResponseStatusException.class,error -> {
            assertThat(error.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(error.getReason()).isEqualTo("CHECKOUT_STATE_CHANGED");
        }); noBusinessWrites();
    }
    @SuppressWarnings("unchecked") ValueOperations<String,String> redis() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class); ValueOperations<String,String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.setIfAbsent(anyString(),anyString(),any(Duration.class))).thenReturn(true);
        service = service(redis); return values;
    }

    @ParameterizedTest @ValueSource(strings={"HUMAN_TAKEN","RESOLVED","REQUIRES_ATTENTION"})
    void freshlyLockedStatusOverridesTheInitialAiHandlingRead(String status) {
        locked.setStatus(status); rejected(null);
        verify(conversations).lockBySellerIdAndId(seller,conversation);
    }
    @Test void disappearedOrNoLongerOwnedConversationCannotCommit() {
        when(conversations.lockBySellerIdAndId(seller,conversation)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.createOrder(request("AI",null))).isInstanceOfSatisfying(ResponseStatusException.class,
                error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
        noBusinessWrites();
    }
    @Test void committedDuplicateAfterTakeoverReturnsReceiptWithoutNotificationOrStockWork() {
        locked.setStatus("HUMAN_TAKEN"); Order order = receipt();
        when(orders.findBySellerIdAndIdempotencyKey(seller,"synthetic-commit-key")).thenReturn(Optional.of(order));
        var result = service.createOrder(request("AI",null));
        assertThat(result.id()).isEqualTo(order.getId()); assertThat(result.duplicate()).isTrue(); noBusinessWrites();
    }
    @Test void manualOrderKeepsItsExistingEligibilityBehavior() {
        locked.setStatus("HUMAN_TAKEN");allowCommit();
        assertThat(service.createOrder(request("MANUAL",null)).status()).isEqualTo(OrderStatus.CONFIRMED);
        verify(conversations,never()).lockBySellerIdAndId(any(),any());
    }
    @ParameterizedTest @ValueSource(strings={"5","invalid","-1"}) void changedOrInvalidEpochCannotCommit(String current) {
        var values = redis();when(values.get(ConversationService.whatsAppAiEpochKey(seller,conversation))).thenReturn(current);
        rejected(4L);
    }
    @Test void matchingExistingEpochAllowsExactlyOneCommit() {
        var values = redis();when(values.get(ConversationService.whatsAppAiEpochKey(seller,conversation))).thenReturn("4");allowCommit();
        assertThat(service.createOrder(request("AI",4L)).status()).isEqualTo(OrderStatus.CONFIRMED);
        verify(products).decrementStockAtomically(eq(productId),eq(seller),eq(1),any());verify(notifications).queueConfirmed(eq(seller),any());
    }
    @Test void absentEpochKeyPreservesTheExistingZeroEpochSemantics() {
        redis();allowCommit();assertThat(service.createOrder(request("AI",0L)).status()).isEqualTo(OrderStatus.CONFIRMED);
    }
    @Test void unavailableRedisFailsClosedWithAnExpectedEpoch() { rejected(0L); }
    @Test void redisFailureFailsClosedWithOnlyTheFixedCode() {
        var values = redis();when(values.get(anyString())).thenThrow(new IllegalStateException("synthetic-private-diagnostic"));rejected(0L);
    }
    @Test void epochMismatchStillReturnsAnAlreadyCommittedReceiptWithoutReprocessing() {
        var values=redis();when(values.get(anyString())).thenReturn("5");Order order=receipt();
        when(orders.findBySellerIdAndIdempotencyKey(seller,"synthetic-commit-key")).thenReturn(Optional.of(order));
        var result=service.createOrder(request("AI",4L));assertThat(result.id()).isEqualTo(order.getId());assertThat(result.duplicate()).isTrue();noBusinessWrites();
    }
    @Test void arbitraryCheckoutIdCannotBypassWhatsAppCommitEligibility() {
        locked.setStatus("HUMAN_TAKEN");
        var request = new OrderDTOs.CreateOrderRequest(seller,conversation,"synthetic-commit-key","Synthetic buyer","0612345678",null,
                "Rabat","Synthetic address",null,null,null,null,List.of(new OrderDTOs.OrderItemRequest(productId,"Synthetic item",1)),
                "AI",UUID.randomUUID(),null,null,null);
        assertThatThrownBy(() -> service.createOrder(request)).isInstanceOfSatisfying(ResponseStatusException.class,
                error -> assertThat(error.getReason()).isEqualTo("CHECKOUT_STATE_CHANGED"));
        noBusinessWrites();
    }
}
