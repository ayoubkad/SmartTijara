package com.smarttijara.conversation;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.smarttijara.instagram.InstagramProperties;
import com.smarttijara.instagram.InstagramSourceMetadata;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.web.server.ResponseStatusException;

class ConversationAiTurnServiceTest {
    private static final Instant NOW = Instant.parse("2026-10-04T20:00:00Z");
    private static final String SOURCE = "private-provider-source";
    private static final String CONTENT = "private-customer-content";
    private static final String REPLY = "private-generated-reply";
    private final UUID seller = UUID.randomUUID(), conversationId = UUID.randomUUID(), integration = UUID.randomUUID();
    private final UUID requestId = UUID.randomUUID();
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final ConversationRepository repository = mock(ConversationRepository.class);
    private final ConversationService conversations = mock(ConversationService.class);
    private final InstagramMessagingGateway sender = mock(InstagramMessagingGateway.class);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final AtomicInteger commits = new AtomicInteger();
    private final Logger logger = (Logger) LoggerFactory.getLogger(ConversationAiTurnService.class);
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final Conversation conversation = new Conversation();
    private ConversationAiTurnService service;
    private String sourceStatus, outboundStatus, outboundId, sourceContent;
    private boolean inserted;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setup() throws Exception {
        conversation.setId(conversationId); conversation.setSellerId(seller); conversation.setChannel("INSTAGRAM");
        conversation.setIntegrationId(integration); conversation.setProviderExternalId("98765432101234567890");
        conversation.setStatus(MessageClassifier.AI_HANDLING); conversation.setLastCustomerMessageAt(NOW.minusSeconds(5));
        sourceStatus = "QUEUED"; sourceContent = CONTENT;
        when(repository.lockBySellerIdAndId(seller, conversationId)).thenReturn(Optional.of(conversation));
        when(repository.save(any())).thenAnswer(i -> i.getArgument(0));
        when(transactions.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        doAnswer(i -> { commits.incrementAndGet(); return null; }).when(transactions).commit(any());
        when(jdbc.query(contains("SELECT id,content"), any(RowMapper.class), eq(seller), eq(conversationId), eq(SOURCE)))
                .thenAnswer(i -> {
                    ResultSet row = mock(ResultSet.class);
                    when(row.getLong("id")).thenReturn(7L);
                    when(row.getString("content")).thenReturn(sourceContent);
                    when(row.getTimestamp("occurred_at")).thenReturn(Timestamp.from(NOW.minusSeconds(5)));
                    when(row.getTimestamp("ai_updated_at")).thenReturn(Timestamp.from(NOW.minusSeconds(5)));
                    when(row.getString("ai_processing_status")).thenReturn(sourceStatus);
                    when(row.getObject("ai_request_id", UUID.class)).thenReturn(requestId);
                    return List.of(((RowMapper<Object>) i.getArgument(1)).mapRow(row, 0));
                });
        when(jdbc.query(contains("SELECT role,content"), any(RowMapper.class), eq(seller), eq(conversationId), eq(InstagramSourceMetadata.LEGACY_ATTACHMENT_PLACEHOLDER), eq(7L),
                eq(Timestamp.from(NOW.minusSeconds(5))), eq(Timestamp.from(NOW.minusSeconds(5))), eq(7L), eq(Timestamp.from(NOW)), eq(7L)))
                .thenReturn(List.of(new ConversationAiTurnService.HistoryMessage("HUMAN", "private-prior-history", NOW.minusSeconds(8))));
        when(jdbc.queryForObject(contains("SELECT MIN(id)"), eq(Long.class), eq(seller), eq(conversationId), eq(requestId)))
                .thenReturn(7L);
        when(jdbc.queryForObject(contains("FROM seller_integrations"), eq(Boolean.class), eq(integration), eq(seller)))
                .thenReturn(true);
        when(jdbc.update(anyString(), any(Object[].class))).thenAnswer(i -> {
            String sql = i.getArgument(0);
            Object[] args = (Object[]) i.getRawArguments()[1];
            if (sql.contains("SET ai_processing_status='GENERATING'")) { sourceStatus = "GENERATING"; return 1; }
            if (sql.contains("SET ai_processing_status=?,ai_updated_at=NOW()")) { sourceStatus = (String) args[0]; return 1; }
            if (sql.contains("SET ai_processing_status=?,ai_request_id=?")) {
                if (!"QUEUED".equals(sourceStatus)) return 0;
                sourceStatus = (String) args[0]; return 1;
            }
            if (sql.contains("INSERT INTO conversation_messages")) {
                if (inserted) return 0;
                inserted = true; outboundId = (String) args[3]; outboundStatus = "SENDING"; return 1;
            }
            if (sql.contains("SET provider_message_id=?,delivery_status='SENT'")) {
                outboundId = (String) args[0]; outboundStatus = "SENT"; return 1;
            }
            if (sql.contains("SET delivery_status='FAILED'")) { outboundStatus = "FAILED"; return 1; }
            return 1;
        });
        when(sender.sendText(any(), any(), anyString(), anyString(), any())).thenReturn("mid.sent");
        InstagramProperties properties = new InstagramProperties(); properties.setEnabled(true);
        service = new ConversationAiTurnService(jdbc, repository, conversations, sender, redis,
                Clock.fixed(NOW, ZoneOffset.UTC), properties, transactions);
        logs.start(); logger.addAppender(logs);
    }

    @AfterEach
    void noPrivateDataInStageLogs() {
        try {
            for (ILoggingEvent event : logs.list) assertThat(event.getFormattedMessage())
                    .doesNotContain(SOURCE, CONTENT, REPLY, "private-prior-history", "secret-provider-error",
                            conversation.getProviderExternalId(), integration.toString());
            for (ILoggingEvent event : logs.list) {
                if (!event.getFormattedMessage().contains("event=AI_CONTEXT_HISTORY_LOADED"))
                    assertThat(event.getFormattedMessage()).doesNotContain(seller.toString());
            }
        } finally { logger.detachAppender(logs); logs.stop(); }
    }

    @Test void eligibleCustomerIsClaimedOnlyOnceWithAuthoritativeContext() {
        var first = service.claim(claimRequest());
        var duplicate = service.claim(claimRequest());
        assertThat(first.result()).isEqualTo("CLAIMED");
        assertThat(first.requestId()).isEqualTo(requestId);
        assertThat(first.message().id()).isEqualTo(SOURCE);
        assertThat(first.message().content()).isEqualTo(CONTENT);
        assertThat(first.conversation().providerExternalId()).isEqualTo("98765432101234567890");
        assertThat(first.conversation().customerPhone()).isNull();
        assertThat(first.history()).hasSize(1);
        assertThat(duplicate.result()).isEqualTo("SKIPPED");
        verify(jdbc, times(1)).update(contains("SET ai_processing_status='GENERATING'"), eq(requestId), eq(7L));
        verifyNoInteractions(sender);
    }

    @Test void contextHistoryMarkerContainsOnlyCorrelationCountsRolesAndTimestamps() {
        service.claim(claimRequest());
        List<String> markers = logs.list.stream().map(ILoggingEvent::getFormattedMessage)
                .filter(message -> message.contains("event=AI_CONTEXT_HISTORY_LOADED")).toList();
        assertThat(markers).hasSize(1);
        assertThat(markers.get(0)).contains("request_id=" + requestId, "seller_id=" + seller,
                "conversation_id=" + conversationId, "channel=INSTAGRAM", "history_message_count=1",
                "batch_source_count=1", "history_character_count=" + "private-prior-history".length(),
                "customer_role_count=0", "human_role_count=1", "ai_role_count=0",
                "oldest_message_timestamp=" + NOW.minusSeconds(8), "newest_history_timestamp=" + NOW.minusSeconds(8));
    }

    @Test void historyCharacterMetadataCountsUnicodeCodePointsWithoutLoggingText() {
        String syntheticText = "س🧵";
        when(jdbc.query(contains("SELECT role,content"), any(RowMapper.class), eq(seller), eq(conversationId), eq(InstagramSourceMetadata.LEGACY_ATTACHMENT_PLACEHOLDER), eq(7L),
                eq(Timestamp.from(NOW.minusSeconds(5))), eq(Timestamp.from(NOW.minusSeconds(5))), eq(7L), eq(Timestamp.from(NOW)), eq(7L)))
                .thenReturn(List.of(new ConversationAiTurnService.HistoryMessage("CUSTOMER", syntheticText, NOW.minusSeconds(8))));
        service.claim(claimRequest());
        String marker = logs.list.stream().map(ILoggingEvent::getFormattedMessage)
                .filter(message -> message.contains("event=AI_CONTEXT_HISTORY_LOADED")).findFirst().orElseThrow();
        assertThat(syntheticText.length()).isEqualTo(3);
        assertThat(marker).contains("history_character_count=2", "customer_role_count=1").doesNotContain(syntheticText);
    }

    @ParameterizedTest @ValueSource(strings = {"HUMAN_TAKEN", "REQUIRES_ATTENTION", "RESOLVED"})
    void humanOrEscalatedConversationCannotGenerate(String status) {
        conversation.setStatus(status);
        assertThat(service.claim(claimRequest()).result()).isEqualTo("SKIPPED");
        assertThat(sourceStatus).isEqualTo("SKIPPED");
        verifyNoInteractions(sender);
        verify(jdbc, never()).query(contains("SELECT role,content"), any(RowMapper.class), any(Object[].class));
    }

    @Test void queueSelectsDurableSourceWithoutProviderCalls() {
        service.queue(seller, conversationId, SOURCE);
        assertThat(sourceStatus).isEqualTo("QUEUED");
        verify(jdbc).update(contains("ai_processing_status IS NULL"), eq("QUEUED"), any(UUID.class),
                eq(seller), eq(conversationId), eq(SOURCE));
        verifyNoInteractions(sender, redis);
    }

    @Test void foreignSellerCannotClaimKnownConversation() {
        UUID foreign = UUID.randomUUID();
        when(repository.lockBySellerIdAndId(foreign, conversationId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.claim(new ConversationAiTurnService.ClaimRequest(foreign, conversationId, SOURCE, "AI_HANDLING")))
                .isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(jdbc, sender);
    }

    @Test void whatsappConversationCannotEnterInstagramTurn() {
        conversation.setChannel("WHATSAPP");
        assertThatThrownBy(() -> service.claim(claimRequest())).isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(jdbc, sender);
    }

    @Test void unknownSourceIsSkippedWithoutGeneration() {
        assertThat(service.claim(new ConversationAiTurnService.ClaimRequest(seller, conversationId, "unknown-mid", "AI_HANDLING")).reason())
                .isEqualTo("SOURCE_NOT_FOUND");
        verifyNoInteractions(sender);
    }

    @Test void generatedReplyCommitsBeforeProviderSendAndDuplicateDoesNotResend() {
        service.claim(claimRequest()); commits.set(0);
        when(sender.sendText(seller, integration, conversation.getProviderExternalId(), REPLY, conversation.getLastCustomerMessageAt()))
                .thenAnswer(i -> { assertThat(commits.get()).isGreaterThanOrEqualTo(1); assertThat(outboundStatus).isEqualTo("SENDING"); return "mid.sent"; });
        service.sendReply(seller, conversationId, SOURCE, requestId, REPLY);
        service.sendReply(seller, conversationId, SOURCE, requestId, REPLY);
        assertThat(outboundStatus).isEqualTo("SENT");
        assertThat(outboundId).isEqualTo("mid.sent");
        assertThat(sourceStatus).isEqualTo("COMPLETED");
        verify(sender, times(1)).sendText(seller, integration, conversation.getProviderExternalId(), REPLY, conversation.getLastCustomerMessageAt());
        verify(conversations).publishProviderAiUpdate(conversation, "mid.sent", REPLY, "SENT", NOW, requestId.toString());
    }

    @Test void sentSuccessMarkerIsEmittedOnlyAfterDeliveryTransactionCommits() {
        service.claim(claimRequest()); commits.set(0);
        doAnswer(i -> {
            assertThat(logs.list).noneMatch(event -> event.getFormattedMessage().contains("INSTAGRAM_SEND_SUCCESS"));
            commits.incrementAndGet(); return null;
        }).when(transactions).commit(any());
        service.sendReply(seller, conversationId, SOURCE, requestId, REPLY);
        assertThat(commits.get()).isEqualTo(2);
        assertThat(logs.list).filteredOn(event -> event.getFormattedMessage().contains("INSTAGRAM_SEND_SUCCESS"))
                .hasSize(1);
    }

    @Test void rollbackAfterProviderAcceptanceDoesNotClaimCommittedSentSuccess() {
        service.claim(claimRequest()); commits.set(0);
        doAnswer(i -> {
            if (commits.incrementAndGet() == 2) throw new IllegalStateException("secret-provider-error");
            return null;
        }).when(transactions).commit(any());
        assertThatThrownBy(() -> service.sendReply(seller, conversationId, SOURCE, requestId, REPLY))
                .isInstanceOf(IllegalStateException.class);
        assertThat(logs.list).noneMatch(event -> event.getFormattedMessage().contains("INSTAGRAM_SEND_SUCCESS"));
        verify(sender, times(1)).sendText(any(), any(), anyString(), anyString(), any());
    }

    @Test void wrongDurableRequestIdCannotUseAnotherTurn() {
        service.claim(claimRequest());
        assertThatThrownBy(() -> service.sendReply(seller, conversationId, SOURCE, UUID.randomUUID(), REPLY))
                .isInstanceOf(ResponseStatusException.class);
        assertThat(inserted).isFalse();
        verifyNoInteractions(sender);
    }

    @Test void takeoverAfterGenerationPersistsReplyButNeverCallsProvider() {
        service.claim(claimRequest());
        doAnswer(i -> { conversation.setStatus(MessageClassifier.HUMAN_TAKEN); return null; }).when(conversations)
                .publishProviderAiUpdate(eq(conversation), anyString(), eq(REPLY), eq("SENDING"), eq(NOW), eq(requestId.toString()));
        service.sendReply(seller, conversationId, SOURCE, requestId, REPLY);
        assertThat(outboundStatus).isEqualTo("FAILED");
        assertThat(conversation.getStatus()).isEqualTo(MessageClassifier.HUMAN_TAKEN);
        verifyNoInteractions(sender);
    }

    @ParameterizedTest @ValueSource(strings = {"expired", "temporary", "timeout", "rate"})
    void sendFailuresPreserveGeneratedReplyAndNeverRetry(String failure) {
        service.claim(claimRequest());
        RuntimeException error = switch (failure) {
            case "expired" -> new ResponseStatusException(HttpStatus.CONFLICT, "secret-provider-error");
            case "rate" -> new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "secret-provider-error");
            case "temporary" -> new ResponseStatusException(HttpStatus.BAD_GATEWAY, "secret-provider-error");
            default -> new IllegalStateException("secret-provider-error");
        };
        when(sender.sendText(any(), any(), anyString(), anyString(), any())).thenThrow(error);
        service.sendReply(seller, conversationId, SOURCE, requestId, REPLY);
        service.sendReply(seller, conversationId, SOURCE, requestId, REPLY);
        assertThat(inserted).isTrue(); assertThat(outboundStatus).isEqualTo("FAILED");
        assertThat(sourceStatus).isEqualTo("FAILED");
        assertThat(conversation.getStatus()).isEqualTo(MessageClassifier.REQUIRES_ATTENTION);
        verify(sender, times(1)).sendText(any(), any(), anyString(), eq(REPLY), any());
    }

    @Test void ambiguousSendingReplyIsNeverResent() {
        service.claim(claimRequest()); inserted = true; outboundStatus = "SENDING";
        service.sendReply(seller, conversationId, SOURCE, requestId, REPLY);
        assertThat(outboundStatus).isEqualTo("SENDING");
        verifyNoInteractions(sender);
    }

    @Test void generationFailureIsDurableAndDoesNotOverrideHumanTakeover() {
        service.claim(claimRequest()); conversation.setStatus(MessageClassifier.HUMAN_TAKEN);
        service.fail(new ConversationAiTurnService.FailRequest(seller, conversationId, SOURCE, requestId,
                ConversationAiTurnService.FailureReason.AI_TIMEOUT));
        assertThat(sourceStatus).isEqualTo("FAILED");
        assertThat(conversation.getStatus()).isEqualTo(MessageClassifier.HUMAN_TAKEN);
        assertThat(inserted).isFalse(); verifyNoInteractions(sender);
    }

    @Test void classificationEscalationUsesAuthoritativeUserText() {
        sourceContent = "human";
        var response = service.claim(new ConversationAiTurnService.ClaimRequest(seller, conversationId, SOURCE, "REQUIRES_ATTENTION"));
        assertThat(response.result()).isEqualTo("SKIPPED");
        assertThat(conversation.getStatus()).isEqualTo(MessageClassifier.REQUIRES_ATTENTION);
        assertThat(sourceStatus).isEqualTo("SKIPPED"); verifyNoInteractions(sender);
    }

    @Test void forgedStreamClassificationCannotEscalatePersistedOrdinaryText() {
        var response = service.claim(new ConversationAiTurnService.ClaimRequest(seller, conversationId, SOURCE, "REQUIRES_ATTENTION"));
        assertThat(response.result()).isEqualTo("CLAIMED");
        assertThat(conversation.getStatus()).isEqualTo(MessageClassifier.AI_HANDLING);
        assertThat(response.message().sourceKind()).isEqualTo("SUPPORTED_TEXT");
        assertThat(response.message().sourceSubtype()).isEqualTo("TEXT");
    }

    private ConversationAiTurnService.ClaimRequest claimRequest() {
        return new ConversationAiTurnService.ClaimRequest(seller, conversationId, SOURCE, "AI_HANDLING");
    }
}
