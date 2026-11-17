package com.smarttijara.conversation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.smarttijara.auth.SellerRepository;
import com.smarttijara.webhook.EvolutionApiService;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

class OrderConfirmedStatusNonRegressionTest {

    private final ConversationRepository conversationRepository = mock(ConversationRepository.class);
    private final SellerRepository sellerRepository = mock(SellerRepository.class);
    private final StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
    private final EvolutionApiService evolutionApiService = mock(EvolutionApiService.class);
    @SuppressWarnings("rawtypes")
    private final StreamOperations streamOperations = mock(StreamOperations.class);
    private ConversationService conversationService;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        when(redisTemplate.opsForStream()).thenReturn(streamOperations);
        when(streamOperations.add(anyString(), anyMap())).thenReturn(RecordId.of("1-0"));
        conversationService = new ConversationService(
                conversationRepository,
                sellerRepository,
                redisTemplate,
                evolutionApiService,
                new ObjectMapper().registerModule(new JavaTimeModule()));
    }

    @Test
    void upsertPreservesOrderConfirmedWhenRoutineOrHotLeadMessageArrivesAndAllowsEscalation() {
        UUID sellerId = UUID.randomUUID();
        UUID conversationId = UUID.randomUUID();
        Conversation existing = new Conversation();
        existing.setId(conversationId);
        existing.setSellerId(sellerId);
        existing.setCustomerPhone("212658957078");
        existing.setStatus(MessageClassifier.ORDER_CONFIRMED);
        existing.setPriorityScore(0);
        existing.setLastActivity(Instant.parse("2026-06-24T10:00:00Z"));

        when(conversationRepository.findOwnedWhatsAppIdByPhone(sellerId, "212658957078"))
                .thenReturn(Optional.of(conversationId));
        when(conversationRepository.lockBySellerIdAndId(sellerId, conversationId)).thenReturn(Optional.of(existing));
        when(conversationRepository.save(any(Conversation.class))).thenAnswer(inv -> inv.getArgument(0));

        ConversationDTOs.ConversationSummary routine = conversationService.upsert(
                sellerId,
                "0658957078",
                "Fatima",
                "شحال وقت التوصيل؟",
                "CUSTOMER",
                MessageClassifier.HOT_LEAD,
                MessageClassifier.priorityDelta(MessageClassifier.HOT_LEAD),
                false,
                "wa-followup-1",
                Instant.parse("2026-06-24T10:05:00Z"));

        assertThat(routine.status()).isEqualTo(MessageClassifier.ORDER_CONFIRMED);
        assertThat(routine.priorityScore()).isZero();

        ConversationDTOs.ConversationSummary escalated = conversationService.upsert(
                sellerId,
                "0658957078",
                "Fatima",
                "مشكل في الطلبية",
                "CUSTOMER",
                MessageClassifier.REQUIRES_ATTENTION,
                MessageClassifier.priorityDelta(MessageClassifier.REQUIRES_ATTENTION),
                false,
                "wa-escalation-1",
                Instant.parse("2026-06-24T10:06:00Z"));

        assertThat(escalated.status()).isEqualTo(MessageClassifier.REQUIRES_ATTENTION);
        assertThat(escalated.priorityScore()).isEqualTo(50);
    }

    @Test
    void releaseRestoresOrderConfirmedAfterManualTakeover() {
        String restored = ConversationService.resolveReleaseStatus(
                MessageClassifier.ORDER_CONFIRMED, "HUMAN", "تمت الإجابة على الزبون");
        assertThat(restored).isEqualTo(MessageClassifier.ORDER_CONFIRMED);
        assertThat(MessageClassifier.restoreInstagramAiStatus(MessageClassifier.ORDER_CONFIRMED))
                .isEqualTo(MessageClassifier.ORDER_CONFIRMED);
    }
}
