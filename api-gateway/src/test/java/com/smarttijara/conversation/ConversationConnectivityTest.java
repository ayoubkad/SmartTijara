package com.smarttijara.conversation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.smarttijara.auth.AuthDTOs;
import com.smarttijara.auth.Seller;
import com.smarttijara.auth.SellerRepository;
import com.smarttijara.webhook.EvolutionApiService;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.data.redis.core.ListOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class ConversationConnectivityTest {
    private final UUID sellerId = UUID.randomUUID();
    private final UUID conversationId = UUID.randomUUID();
    private final ConversationRepository conversations = mock(ConversationRepository.class);
    private final SellerRepository sellers = mock(SellerRepository.class);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final EvolutionApiService evolution = mock(EvolutionApiService.class);
    private final ConversationService service = new ConversationService(conversations, sellers, redis, evolution,
            new ObjectMapper().registerModule(new JavaTimeModule()));
    private Conversation conversation;

    @BeforeEach
    void setUp() {
        conversation = new Conversation();
        conversation.setId(conversationId);
        conversation.setSellerId(sellerId);
        conversation.setCustomerPhone("212600000000");
        conversation.setStatus(MessageClassifier.HUMAN_TAKEN);
        conversation.setLastMessage("Preserved historical message");
        conversation.setLastMessageRole("CUSTOMER");
        conversation.setLastMessageId("history-1");
        when(conversations.findBySellerIdAndId(sellerId, conversationId)).thenReturn(Optional.of(conversation));
        when(conversations.lockBySellerIdAndId(sellerId, conversationId)).thenReturn(Optional.of(conversation));
    }

    @ParameterizedTest
    @EnumSource(value = AuthDTOs.WhatsAppProvisioningStatus.class, names = "READY", mode = EnumSource.Mode.EXCLUDE)
    void rejectsSendingOfflineWithoutChangingHistory(AuthDTOs.WhatsAppProvisioningStatus state) {
        Seller seller = new Seller();
        seller.setWhatsAppStatus(state);
        when(sellers.findById(sellerId)).thenReturn(Optional.of(seller));

        assertThatThrownBy(() -> service.sendMessage(sellerId, conversationId, "New message", "client-correlation"))
                .isInstanceOfSatisfying(ResponseStatusException.class, error -> {
                    assertThat(error.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(error.getReason()).isEqualTo("WHATSAPP_UNAVAILABLE");
                });

        verifyNoInteractions(evolution, redis);
        verify(conversations, never()).save(any());
        assertThat(conversation.getLastMessage()).isEqualTo("Preserved historical message");
    }

    @Test
    void unavailableSellerCannotSend() {
        when(sellers.findById(sellerId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.sendMessage(sellerId, conversationId, "New message", null))
                .isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(evolution, redis);
    }

    @Test
    @SuppressWarnings("unchecked")
    void connectedSellerCanSendThroughExistingEvolutionIntegration() {
        Seller seller = new Seller();
        seller.setWhatsAppStatus(AuthDTOs.WhatsAppProvisioningStatus.READY);
        when(sellers.findById(sellerId)).thenReturn(Optional.of(seller));
        // Redis failure remains the existing history fallback; it does not mask Evolution send.
        when(conversations.save(conversation)).thenReturn(conversation);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);

        service.sendMessage(sellerId, conversationId, " New message ", "client-correlation");

        verify(evolution).sendTextMessage(sellerId, "212600000000@s.whatsapp.net", "New message");
        assertThat(conversation.getLastMessage()).isEqualTo("New message");
    }

    @Test
    @SuppressWarnings("unchecked")
    void manualCustomerReplyKeepsTheSentTextAndHistoryConsistentWithoutTechnicalIds() {
        Seller seller = new Seller();
        seller.setWhatsAppStatus(AuthDTOs.WhatsAppProvisioningStatus.READY);
        when(sellers.findById(sellerId)).thenReturn(Optional.of(seller));
        when(conversations.save(conversation)).thenReturn(conversation);
        when(redis.opsForValue()).thenReturn(mock(ValueOperations.class));

        ConversationDTOs.ConversationSummary summary = service.sendMessage(sellerId, conversationId,
                " Votre commande CMD-000069 a été modifiée. ", "client-correlation");

        verify(evolution).sendTextMessage(sellerId, "212600000000@s.whatsapp.net", "Votre commande a été modifiée.");
        assertThat(summary.lastMessage()).isEqualTo("Votre commande a été modifiée.");
        assertThat(conversation.getLastMessage()).isEqualTo(summary.lastMessage());
    }

    @Test
    @SuppressWarnings("unchecked")
    void historicalMessagesRemainReadableWithoutAnyConnectionStateRead() {
        ListOperations<String, String> history = mock(ListOperations.class);
        when(redis.opsForList()).thenReturn(history);
        when(history.size(anyString())).thenReturn(1L);
        when(history.range(anyString(), eq(0L), eq(0L))).thenReturn(List.of(
                "{\"id\":\"history-1\",\"role\":\"CUSTOMER\",\"content\":\"Preserved historical message\",\"createdAt\":\"2026-10-02T10:00:00Z\"}"));

        ConversationDTOs.ConversationDetail detail = service.detail(sellerId, conversationId, null, 20);

        assertThat(detail.messages()).hasSize(1);
        assertThat(detail.messages().get(0).id()).isEqualTo("history-1");
        verifyNoInteractions(sellers, evolution);
    }
}
