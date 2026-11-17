package com.smarttijara.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.smarttijara.conversation.Conversation;
import com.smarttijara.conversation.ConversationOrderConfirmationService;
import com.smarttijara.conversation.ConversationRepository;
import com.smarttijara.conversation.MessageClassifier;
import com.smarttijara.notification.SellerNotificationDTOs.LowStockAlert;
import com.smarttijara.notification.SellerNotificationService;
import com.smarttijara.product.ProductRepository;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

class OrderConfirmationAndNotificationTest {

    private final ConversationRepository conversationRepository = mock(ConversationRepository.class);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    @SuppressWarnings("rawtypes")
    private final StreamOperations streamOperations = mock(StreamOperations.class);
    private final SellerNotificationService sellerNotifications = mock(SellerNotificationService.class);
    private final ProductRepository productRepository = mock(ProductRepository.class);
    private final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());

    private ConversationOrderConfirmationService conversationOrderConfirmation;
    private OrderConfirmationEffects effects;
    private UUID sellerId;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        sellerId = UUID.randomUUID();
        when(redis.opsForStream()).thenReturn(streamOperations);
        when(streamOperations.add(anyString(), anyMap())).thenReturn(RecordId.of("1-0"));
        when(conversationRepository.save(any(Conversation.class))).thenAnswer(inv -> inv.getArgument(0));
        conversationOrderConfirmation = new ConversationOrderConfirmationService(conversationRepository, redis, mapper);
        effects = new OrderConfirmationEffects(conversationOrderConfirmation, sellerNotifications, productRepository, 5);
    }

    @Test
    void transitionsHotLeadToOrderConfirmedAndEmitsOrderAndLowStockNotifications() {
        UUID conversationId = UUID.randomUUID();
        UUID lowProductId = UUID.randomUUID();
        UUID healthyProductId = UUID.randomUUID();

        Conversation conversation = new Conversation();
        conversation.setId(conversationId);
        conversation.setSellerId(sellerId);
        conversation.setChannel("WHATSAPP");
        conversation.setCustomerPhone("212658957078");
        conversation.setStatus(MessageClassifier.HOT_LEAD);
        conversation.setPriorityScore(20);
        when(conversationRepository.lockBySellerIdAndId(sellerId, conversationId)).thenReturn(Optional.of(conversation));

        when(productRepository.findCurrentStockQuantity(sellerId, lowProductId)).thenReturn(Optional.of(3));
        when(productRepository.findCurrentStockQuantity(sellerId, healthyProductId)).thenReturn(Optional.of(12));

        Order order = new Order();
        order.setId(UUID.randomUUID());
        order.setOrderNumber(15L);
        order.setSellerId(sellerId);
        order.setConversationId(conversationId);
        order.setDeliveryName("Nadia");
        order.setTotalAmount(new BigDecimal("350.00"));
        order.setCurrency("MAD");

        effects.onConfirmedOrderCreated(order, List.of(
                new OrderItemPreparationService.StockDemand(lowProductId, "Huile d'Argan", 2),
                new OrderItemPreparationService.StockDemand(healthyProductId, "Savon Beldi", 1)
        ));

        assertThat(conversation.getStatus()).isEqualTo(MessageClassifier.ORDER_CONFIRMED);
        assertThat(conversation.getPriorityScore()).isZero();
        verify(streamOperations).add(anyString(), anyMap());
        verify(redis).convertAndSend(anyString(), anyString());
        verify(sellerNotifications).recordOrderConfirmed(order, "WHATSAPP");

        ArgumentCaptor<LowStockAlert> stockAlert = ArgumentCaptor.forClass(LowStockAlert.class);
        verify(sellerNotifications).recordLowStockAlert(stockAlert.capture());
        assertThat(stockAlert.getValue().productId()).isEqualTo(lowProductId);
        assertThat(stockAlert.getValue().remainingStock()).isEqualTo(3);
    }

    @Test
    void fallsBackToNormalizedPhoneLookupAndPreservesHumanTakenPreviousStatus() {
        Conversation conversation = new Conversation();
        conversation.setId(UUID.randomUUID());
        conversation.setSellerId(sellerId);
        conversation.setChannel("WHATSAPP");
        conversation.setCustomerPhone("212612345678");
        conversation.setStatus(MessageClassifier.HUMAN_TAKEN);
        conversation.setPreviousStatus(MessageClassifier.HOT_LEAD);
        when(conversationRepository.findBySellerIdAndCustomerPhone(sellerId, "212612345678"))
                .thenReturn(Optional.of(conversation));

        var resolvedChannel = conversationOrderConfirmation.markOrderConfirmed(sellerId, null, "0612345678");

        assertThat(resolvedChannel).contains("WHATSAPP");
        assertThat(conversation.getStatus()).isEqualTo(MessageClassifier.HUMAN_TAKEN);
        assertThat(conversation.getPreviousStatus()).isEqualTo(MessageClassifier.ORDER_CONFIRMED);
        verify(streamOperations, never()).add(anyString(), anyMap());
    }
}
