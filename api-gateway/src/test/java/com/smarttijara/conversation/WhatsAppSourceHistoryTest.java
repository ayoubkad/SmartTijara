package com.smarttijara.conversation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.smarttijara.order.WhatsAppPurchaseService;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

class WhatsAppSourceHistoryTest {
    private final ConversationService conversations = mock(ConversationService.class);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final WhatsAppPurchaseService purchases = mock(WhatsAppPurchaseService.class);
    private final ConversationHistoryService history = new ConversationHistoryService(conversations, redis);
    private final UUID seller = UUID.randomUUID();
    private final UUID conversation = UUID.randomUUID();
    private final Instant occurred = Instant.parse("2026-10-23T10:00:00Z");
    private final Clock sourceClock = mock(Clock.class);
    private final AtomicReference<Instant> receivedAt = new AtomicReference<>(occurred);
    private static final String PHONE = "212612345678";
    private static final String MESSAGE = "synthetic-real-customer-source";

    @BeforeEach @SuppressWarnings("unchecked") void setup() {
        history.setWhatsAppPurchases(purchases);
        history.setSourceClock(sourceClock);
        receivedAt.set(occurred);
        when(sourceClock.instant()).thenAnswer(invocation -> receivedAt.get());
        var summary = mock(ConversationDTOs.ConversationSummary.class);
        when(summary.id()).thenReturn(conversation);
        when(conversations.upsert(eq(seller), eq(PHONE), anyString(), anyString(), eq("CUSTOMER"),
                anyString(), eq(0), eq(false), eq(MESSAGE), isNull())).thenReturn(summary);
        when(conversations.whatsAppAiEpoch(seller, conversation)).thenReturn(7L);
        doReturn("00000000001792749600000000000").when(redis).execute(any(RedisScript.class), anyList(), any(), any());
        when(conversations.appendHistory(eq(seller), eq(PHONE), anyString(), anyString(), eq(MESSAGE),
                any(Instant.class), eq(conversation), isNull())).thenReturn(MESSAGE);
    }

    @Test void actualInboundPersistsTheProviderTimestampAndCurrentOwnedEpoch() {
        var routing = history.recordIncomingMessage(seller, PHONE, "Synthetic buyer", "Je confirme", "AI_HANDLING", MESSAGE, occurred);
        verify(purchases).recordCustomerSource(eq(seller), eq(conversation), eq(7L), eq(MESSAGE), eq("Je confirme"), eq(occurred), any(Instant.class));
        assertThat(routing.conversationId()).isEqualTo(conversation);
        assertThat(routing.aiEpoch()).isEqualTo(7);
    }

    @Test void legacyInboundWithoutTimestampDoesNotInventOne() {
        history.recordIncomingMessage(seller, PHONE, "Synthetic buyer", "Je confirme", "AI_HANDLING", MESSAGE);
        verify(purchases).recordCustomerSource(eq(seller), eq(conversation), eq(7L), eq(MESSAGE), eq("Je confirme"), isNull(), any(Instant.class));
    }

    @Test void receiptTimeIsCapturedBeforeWaitingForTheConversationUpsertLock() {
        var summary = mock(ConversationDTOs.ConversationSummary.class);
        when(summary.id()).thenReturn(conversation);
        doAnswer(invocation -> {
            receivedAt.set(occurred.plusSeconds(60));
            return summary;
        }).when(conversations).upsert(eq(seller), eq(PHONE), anyString(), anyString(), eq("CUSTOMER"),
                anyString(), eq(0), eq(false), eq(MESSAGE), isNull());
        history.recordIncomingMessage(seller, PHONE, "Synthetic buyer", "Je confirme", "AI_HANDLING", MESSAGE, occurred);
        verify(purchases).recordCustomerSource(seller, conversation, 7L, MESSAGE, "Je confirme", occurred, occurred);
    }

    @Test void anEarlierHttpIngressTimeIsPreservedAcrossAsyncProcessing() {
        Instant ingress = occurred.minusSeconds(45);
        history.recordIncomingMessage(seller, PHONE, "Synthetic buyer", "Je confirme", "AI_HANDLING", MESSAGE, occurred, ingress);
        verify(purchases).recordCustomerSource(seller, conversation, 7L, MESSAGE, "Je confirme", occurred, ingress);
    }

    @ParameterizedTest @ValueSource(strings = {"CUSTOMER", "AI", "ASSISTANT", "SELLER"})
    void genericHistoryAppendCannotForgeARealInboundApprovalSource(String role) {
        history.recordMessage(seller, PHONE, role, "Je confirme", MESSAGE, occurred, conversation);
        verifyNoInteractions(purchases);
    }
}
