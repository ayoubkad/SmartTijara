package com.smarttijara.conversation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.smarttijara.auth.SellerRepository;
import com.smarttijara.webhook.EvolutionApiService;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.redis.core.ListOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

class ConversationDetailBatchEnrichmentTest {

    private final ConversationRepository conversationRepository = mock(ConversationRepository.class);
    private final SellerRepository sellerRepository = mock(SellerRepository.class);
    private final StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
    private final EvolutionApiService evolutionApiService = mock(EvolutionApiService.class);
    @SuppressWarnings("unchecked")
    private final ListOperations<String, String> listOperations = mock(ListOperations.class);
    private final ObjectMapper objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());
    private final UUID sellerId = UUID.randomUUID();

    private ConversationService conversationService;

    @BeforeEach
    void setUp() {
        conversationService = new ConversationService(
                conversationRepository, sellerRepository, redisTemplate, evolutionApiService, objectMapper);
    }

    @Test
    void detailBatchEnrichesAllMessagesOnceInsteadOfPerMessage() throws Exception {
        var media = mock(ConversationMediaRepository.class);
        conversationService.setMedia(media);
        UUID conversationId = UUID.randomUUID();
        Conversation conversation = new Conversation();
        conversation.setId(conversationId);
        conversation.setSellerId(sellerId);
        conversation.setCustomerPhone("212658957078");
        conversation.setStatus(MessageClassifier.AI_HANDLING);

        when(conversationRepository.findBySellerIdAndId(sellerId, conversationId)).thenReturn(Optional.of(conversation));
        when(redisTemplate.opsForList()).thenReturn(listOperations);
        when(listOperations.size(anyString())).thenReturn(2L);
        when(listOperations.range(anyString(), eq(0L), eq(1L))).thenReturn(List.of(
                messagePayload("wa-1", "CUSTOMER", "ok", "2026-05-28T10:00:00Z"),
                messagePayload("wa-2", "AI", "voila", "2026-05-28T10:00:05Z")));
        when(media.enrichAll(eq(sellerId), eq(conversationId), anyList())).thenAnswer(inv -> inv.getArgument(2));

        ConversationDTOs.ConversationDetail detail = conversationService.detail(sellerId, conversationId, null, 20);

        assertThat(detail.messages()).hasSize(2);
        verify(media, times(1)).enrichAll(eq(sellerId), eq(conversationId), argThat(list -> list.size() == 2));
        verify(media, never()).enrich(any(), any(), any());
    }

    @Test
    void instagramDetailBatchEnrichesProviderHistoryOnceInsteadOfPerMessage() {
        var media = mock(ConversationMediaRepository.class);
        var providerMessages = mock(ConversationMessageRepository.class);
        conversationService.setMedia(media);
        conversationService.setInstagramSupport(providerMessages, mock(InstagramMessagingGateway.class));
        UUID conversationId = UUID.randomUUID();
        Conversation conversation = new Conversation();
        conversation.setId(conversationId);
        conversation.setSellerId(sellerId);
        conversation.setChannel("INSTAGRAM");
        conversation.setIntegrationId(UUID.randomUUID());
        conversation.setProviderExternalId("17841400000000001");
        conversation.setStatus(MessageClassifier.AI_HANDLING);

        ConversationMessage m1 = mock(ConversationMessage.class);
        when(m1.toChatMessage()).thenReturn(new ConversationDTOs.ChatMessage(
                "mid-1", "CUSTOMER", "Salam", Instant.parse("2026-06-01T10:00:00Z"),
                null, null, null, null, null, null, null, null, null));
        ConversationMessage m2 = mock(ConversationMessage.class);
        when(m2.toChatMessage()).thenReturn(new ConversationDTOs.ChatMessage(
                "mid-2", "AI", "Marhba", Instant.parse("2026-06-01T10:01:00Z"),
                null, null, null, null, null, null, null, null, null));

        when(conversationRepository.findBySellerIdAndId(sellerId, conversationId)).thenReturn(Optional.of(conversation));
        when(providerMessages.history(eq(sellerId), eq(conversationId), anyLong(), any(PageRequest.class)))
                .thenReturn(List.of(m2, m1));
        when(media.enrichAll(eq(sellerId), eq(conversationId), anyList())).thenAnswer(inv -> inv.getArgument(2));

        ConversationDTOs.ConversationDetail detail = conversationService.detail(sellerId, conversationId, null, 20);

        assertThat(detail.messages()).extracting(ConversationDTOs.ChatMessage::id).containsExactly("mid-1", "mid-2");
        verify(media, times(1)).enrichAll(eq(sellerId), eq(conversationId), argThat(list -> list.size() == 2));
        verify(media, never()).enrich(any(), any(), any());
    }

    private String messagePayload(String id, String role, String content, String createdAt) throws Exception {
        return objectMapper.writeValueAsString(Map.of(
                "id", id,
                "messageId", id,
                "role", role,
                "content", content,
                "createdAt", createdAt));
    }
}
