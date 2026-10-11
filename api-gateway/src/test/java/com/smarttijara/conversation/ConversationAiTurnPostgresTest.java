package com.smarttijara.conversation;

import static com.smarttijara.testsupport.PgVectorPostgresContainer.create;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.smarttijara.instagram.InstagramProperties;
import com.smarttijara.instagram.InstagramSourceMetadata;
import com.smarttijara.testsupport.TestFlywayPostgresConfiguration;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@DataJpaTest
@Testcontainers
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(TestFlywayPostgresConfiguration.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class ConversationAiTurnPostgresTest {
    @Container static final PostgreSQLContainer<?> postgres = create();
    @DynamicPropertySource static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }
    @Autowired private ConversationRepository repository;
    @Autowired private ConversationMessageRepository messages;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactionManager;
    private final ConversationService conversations = mock(ConversationService.class);
    private final InstagramMessagingGateway sender = mock(InstagramMessagingGateway.class);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private UUID seller, foreign, integration, conversationId;
    private ConversationAiTurnService service;
    private final String source = "mid.source.test";

    @BeforeEach void seed() {
        seller = UUID.randomUUID(); foreign = UUID.randomUUID(); integration = UUID.randomUUID(); conversationId = UUID.randomUUID();
        for (UUID owner : List.of(seller, foreign)) jdbc.update("""
                INSERT INTO sellers(id,name,email,password,created_at,updated_at)
                VALUES (?,'AI turn test seller',?,'test-hash',NOW(),NOW())
                """, owner, owner + "@example.test");
        jdbc.update("""
                INSERT INTO seller_integrations(id,seller_id,provider,provider_account_id,status)
                VALUES (?,?,'INSTAGRAM',?,'CONNECTED')
                """, integration, seller, integration.toString());
        jdbc.update("""
                INSERT INTO conversations(id,seller_id,channel,integration_id,provider_external_id,status,
                    priority_score,last_activity,last_customer_message_at,created_at,updated_at)
                VALUES (?,?,'INSTAGRAM',?,'98765432101234567890','AI_HANDLING',0,NOW(),NOW(),NOW(),NOW())
                """, conversationId, seller, integration);
        jdbc.update("""
                INSERT INTO conversation_messages(seller_id,conversation_id,integration_id,provider_message_id,role,content,occurred_at)
                VALUES (?,?,?,?,'CUSTOMER','test inbound text',NOW())
                """, seller, conversationId, integration, source);
        InstagramProperties properties = new InstagramProperties(); properties.setEnabled(true);
        service = new ConversationAiTurnService(jdbc, repository, conversations, sender, redis,
                Clock.systemUTC(), properties, transactionManager);
        when(sender.sendText(any(), any(), anyString(), anyString(), any())).thenReturn("mid.provider.sent");
    }

    @AfterEach void cleanup() {
        jdbc.update("DELETE FROM conversations WHERE seller_id=?", seller);
        jdbc.update("DELETE FROM seller_integrations WHERE seller_id=?", seller);
        jdbc.update("DELETE FROM sellers WHERE id IN (?,?)", seller, foreign);
    }

    @Test void durableClaimSurvivesNewServiceAndDuplicateStreamEvent() {
        service.queue(seller, conversationId, source);
        var first = service.claim(request(seller));
        var duplicate = service.claim(request(seller));
        assertThat(first.result()).isEqualTo("CLAIMED");
        assertThat(first.message().id()).isEqualTo(source);
        assertThat(first.conversation().customerPhone()).isNull();
        assertThat(duplicate.result()).isEqualTo("SKIPPED");
        assertThat(state()).isEqualTo("GENERATING");
        assertThat(first.requestId()).isEqualTo(jdbc.queryForObject(
                "SELECT ai_request_id FROM conversation_messages WHERE conversation_id=? AND role='CUSTOMER'", UUID.class, conversationId));
        verifyNoInteractions(sender);
    }

    @Test void successPersistsReplyBeforeProviderCallAndUniqueSourcePreventsResend() {
        var claimed = claimed();
        when(sender.sendText(eq(seller), eq(integration), eq("98765432101234567890"), eq("test AI reply"), any()))
                .thenAnswer(i -> {
                    // This uses the real database connection outside the preparation transaction.
                    assertThat(jdbc.queryForObject("SELECT delivery_status FROM conversation_messages WHERE conversation_id=? AND role='AI'",
                            String.class, conversationId)).isEqualTo("SENDING");
                    return "mid.provider.sent";
                });
        service.sendReply(seller, conversationId, source, claimed.requestId(), "test AI reply");
        service.sendReply(seller, conversationId, source, claimed.requestId(), "different duplicate text");
        assertThat(state()).isEqualTo("COMPLETED");
        assertThat(jdbc.queryForMap("SELECT content,provider_message_id,delivery_status,source_message_id FROM conversation_messages WHERE conversation_id=? AND role='AI'", conversationId))
                .containsEntry("content", "test AI reply").containsEntry("provider_message_id", "mid.provider.sent")
                .containsEntry("delivery_status", "SENT").containsEntry("source_message_id", source);
        var reloaded = messages.history(seller, conversationId, Long.MAX_VALUE, PageRequest.of(0, 20)).stream()
                .filter(message -> "AI".equals(message.getRole())).findFirst().orElseThrow().toChatMessage();
        assertThat(reloaded.id()).isEqualTo("mid.provider.sent");
        assertThat(reloaded.clientSideCorrelationId()).isEqualTo(claimed.requestId().toString());
        assertThat(reloaded.deliveryStatus()).isEqualTo("SENT");
        verify(sender, times(1)).sendText(eq(seller), eq(integration), anyString(), anyString(), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"AI_HANDLING", "HOT_LEAD"})
    void degradedQuotaReplyIsDurableSentOnceAndDoesNotEscalate(String status) {
        jdbc.update("UPDATE conversations SET status=? WHERE id=?", status, conversationId);
        addSource("mid.degraded.second", "second synthetic fragment");
        queueSources(source, "mid.degraded.second");
        var claim = batch(source, "mid.degraded.second");
        var metadata = AiReplyMetadata.from("DEGRADED", "QUOTA_OR_RATE_LIMIT");
        var metrics = new SimpleMeterRegistry();
        service.setReplyMetrics(new AiReplyMetrics(metrics));
        assertThat(service.sendReply(seller, conversationId, source, claim.requestId(), "Synthetic safe fallback", metadata))
                .isEqualTo("SENT");
        assertThat(service.sendReply(seller, conversationId, source, claim.requestId(), "Duplicate fallback", metadata))
                .isEqualTo("SKIPPED");
        assertThat(sourceStates()).containsExactly("COMPLETED", "COMPLETED");
        assertThat(jdbc.queryForObject("SELECT status FROM conversations WHERE id=?", String.class, conversationId))
                .isEqualTo(status);
        assertThat(jdbc.queryForMap("""
                SELECT generation_outcome,failure_category,delivery_status,source_message_id,ai_request_id
                FROM conversation_messages WHERE conversation_id=? AND role='AI'
                """, conversationId)).containsEntry("generation_outcome", "DEGRADED")
                .containsEntry("failure_category", "QUOTA_OR_RATE_LIMIT").containsEntry("delivery_status", "SENT")
                .containsEntry("source_message_id", source).containsEntry("ai_request_id", claim.requestId());
        var reloaded = messages.history(seller, conversationId, Long.MAX_VALUE, PageRequest.of(0, 20)).stream()
                .filter(message -> "AI".equals(message.getRole())).findFirst().orElseThrow().toChatMessage();
        assertThat(reloaded.generationOutcome()).isEqualTo("DEGRADED");
        assertThat(reloaded.failureCategory()).isEqualTo("QUOTA_OR_RATE_LIMIT");
        assertThat(metrics.get("smarttijara.ai.fallback.sent").tag("channel", "INSTAGRAM")
                .tag("failure_category", "QUOTA_OR_RATE_LIMIT").counter().count()).isEqualTo(1);
        verify(sender, times(1)).sendText(eq(seller), eq(integration), anyString(), anyString(), any());
        assertThat(batch(source, "mid.degraded.second").result()).isEqualTo("SKIPPED");
    }

    @Test void concurrentDegradedRepliesProduceOneDurableResponseAndOneProviderSend() throws Exception {
        var claim = claimed();
        var metadata = AiReplyMetadata.from("DEGRADED", "QUOTA_OR_RATE_LIMIT");
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var one = executor.submit(() -> {
                ready.countDown(); start.await(5, TimeUnit.SECONDS);
                return service.sendReply(seller, conversationId, source, claim.requestId(), "First safe fallback", metadata);
            });
            var two = executor.submit(() -> {
                ready.countDown(); start.await(5, TimeUnit.SECONDS);
                return service.sendReply(seller, conversationId, source, claim.requestId(), "Second safe fallback", metadata);
            });
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue(); start.countDown();
            assertThat(List.of(one.get(10, TimeUnit.SECONDS), two.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder("SENT", "SKIPPED");
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM conversation_messages WHERE conversation_id=? AND role='AI'",
                Integer.class, conversationId)).isEqualTo(1);
        assertThat(state()).isEqualTo("COMPLETED");
        verify(sender, times(1)).sendText(any(), any(), anyString(), anyString(), any());
    }

    @Test void takeoverImmediatelyBeforeDegradedSendBlocksTransportAndPreservesMetadata() {
        var claim = claimed();
        var metadata = AiReplyMetadata.from("DEGRADED", "TIMEOUT");
        doAnswer(invocation -> {
            jdbc.update("UPDATE conversations SET status='HUMAN_TAKEN' WHERE id=?", conversationId);
            return null;
        }).when(conversations).publishProviderAiUpdate(any(), anyString(), anyString(), eq("SENDING"), any(), anyString(), eq(metadata));
        assertThat(service.sendReply(seller, conversationId, source, claim.requestId(), "Safe fallback", metadata))
                .isEqualTo("SKIPPED");
        assertThat(state()).isEqualTo("SKIPPED");
        assertThat(jdbc.queryForMap("SELECT delivery_status,generation_outcome,failure_category FROM conversation_messages WHERE conversation_id=? AND role='AI'",
                conversationId)).containsEntry("delivery_status", "FAILED").containsEntry("generation_outcome", "DEGRADED")
                .containsEntry("failure_category", "TIMEOUT");
        assertThat(jdbc.queryForObject("SELECT status FROM conversations WHERE id=?", String.class, conversationId))
                .isEqualTo("HUMAN_TAKEN");
        verifyNoInteractions(sender);
    }

    @Test void degradedTransportFailureEscalatesAndDoesNotRetryThePreparedReply() {
        var claim = claimed();
        var metadata = AiReplyMetadata.from("DEGRADED", "TEMPORARY_PROVIDER_ERROR");
        var metrics = new SimpleMeterRegistry(); service.setReplyMetrics(new AiReplyMetrics(metrics));
        when(sender.sendText(any(), any(), anyString(), anyString(), any()))
                .thenThrow(new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Synthetic provider failure"));
        assertThat(service.sendReply(seller, conversationId, source, claim.requestId(), "Safe fallback", metadata)).isEqualTo("UNKNOWN");
        assertThat(service.sendReply(seller, conversationId, source, claim.requestId(), "Must not retry", metadata)).isEqualTo("SKIPPED");
        assertThat(state()).isEqualTo("FAILED");
        assertThat(jdbc.queryForObject("SELECT status FROM conversations WHERE id=?", String.class, conversationId))
                .isEqualTo("REQUIRES_ATTENTION");
        assertThat(metrics.get("smarttijara.ai.fallback.send.failed").tag("channel", "INSTAGRAM").counter().count()).isEqualTo(1);
        assertThat(metrics.find("smarttijara.ai.fallback.sent").counter()).isNull();
        verify(sender, times(1)).sendText(any(), any(), anyString(), anyString(), any());
    }

    @Test void generationMetadataConstraintsRejectPermanentOrUnclassifiedDegradedReplies() {
        for (Object[] invalid : List.of(new Object[]{null, "TIMEOUT"}, new Object[]{"DEGRADED", null},
                new Object[]{"DEGRADED", "AUTH_ERROR"}, new Object[]{"FAILED", "TIMEOUT"})) {
            assertThatThrownBy(() -> jdbc.update("""
                    INSERT INTO conversation_messages(seller_id,conversation_id,integration_id,provider_message_id,role,
                        content,occurred_at,generation_outcome,failure_category)
                    VALUES (?,?,?,?,'AI','Synthetic fallback',NOW(),?,?)
                    """, seller, conversationId, integration, "invalid." + UUID.randomUUID(), invalid[0], invalid[1]))
                    .isInstanceOf(DataIntegrityViolationException.class);
        }
    }

    @Test void apiFailurePreservesGeneratedTextAndRecordsTerminalFailureWithoutRetry() {
        var claimed = claimed();
        when(sender.sendText(any(), any(), anyString(), anyString(), any()))
                .thenThrow(new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Provider failure"));
        service.sendReply(seller, conversationId, source, claimed.requestId(), "preserved generated reply");
        service.sendReply(seller, conversationId, source, claimed.requestId(), "duplicate reply");
        assertThat(state()).isEqualTo("FAILED");
        assertThat(jdbc.queryForMap("SELECT content,delivery_status FROM conversation_messages WHERE conversation_id=? AND role='AI'", conversationId))
                .containsEntry("content", "preserved generated reply").containsEntry("delivery_status", "FAILED");
        assertThat(jdbc.queryForObject("SELECT status FROM conversations WHERE id=?", String.class, conversationId))
                .isEqualTo("REQUIRES_ATTENTION");
        verify(sender, times(1)).sendText(any(), any(), anyString(), anyString(), any());
    }

    @Test void providerAcceptanceFollowedBySqlRollbackRemainsAmbiguousAndIsNeverResent() {
        var claim = claimed();
        jdbc.update("""
                INSERT INTO conversation_messages(seller_id,conversation_id,integration_id,provider_message_id,role,content,occurred_at)
                VALUES (?,?,?,'mid.provider.sent','HUMAN','prior provider response',NOW())
                """, seller, conversationId, integration);
        assertThatThrownBy(() -> service.sendReply(seller, conversationId, source, claim.requestId(), "ambiguous accepted reply"))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThat(state()).isEqualTo("GENERATING");
        assertThat(jdbc.queryForMap("SELECT content,delivery_status FROM conversation_messages WHERE conversation_id=? AND role='AI'", conversationId))
                .containsEntry("content", "ambiguous accepted reply").containsEntry("delivery_status", "SENDING");
        service.sendReply(seller, conversationId, source, claim.requestId(), "must not resend");
        verify(sender, times(1)).sendText(any(), any(), anyString(), anyString(), any());
    }

    @Test void takeoverAfterClaimPreventsSendAndKeepsMerchantOwnership() {
        var claimed = claimed();
        jdbc.update("UPDATE conversations SET status='HUMAN_TAKEN' WHERE id=?", conversationId);
        service.sendReply(seller, conversationId, source, claimed.requestId(), "generated before takeover");
        assertThat(state()).isEqualTo("SKIPPED");
        assertThat(jdbc.queryForObject("SELECT delivery_status FROM conversation_messages WHERE conversation_id=? AND role='AI'", String.class, conversationId))
                .isEqualTo("FAILED");
        assertThat(jdbc.queryForObject("SELECT status FROM conversations WHERE id=?", String.class, conversationId))
                .isEqualTo("HUMAN_TAKEN");
        verifyNoInteractions(sender);
    }

    @Test void tenantCannotClaimOrSendAnotherSellersSource() {
        var claimed = claimed();
        assertThatThrownBy(() -> service.claim(request(foreign))).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> service.sendReply(foreign, conversationId, source, claimed.requestId(), "foreign reply"))
                .isInstanceOf(ResponseStatusException.class);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM conversation_messages WHERE conversation_id=? AND role='AI'", Integer.class, conversationId))
                .isZero();
        verifyNoInteractions(sender);
    }

    @Test void historyExcludesCurrentSourceAndFailedGeneratedReplies() {
        jdbc.update("""
                INSERT INTO conversation_messages(seller_id,conversation_id,integration_id,provider_message_id,role,content,occurred_at)
                VALUES (?,?,?,'mid.prior','HUMAN','prior human response',NOW())
                """, seller, conversationId, integration);
        jdbc.update("""
                INSERT INTO conversation_messages(seller_id,conversation_id,integration_id,provider_message_id,role,content,occurred_at,delivery_status,source_message_id)
                VALUES (?,?,?,'ai.failed','AI','failed private response',NOW(),'FAILED','older-source')
                """, seller, conversationId, integration);
        jdbc.update("DELETE FROM conversation_messages WHERE conversation_id=? AND provider_message_id=?", conversationId, source);
        jdbc.update("""
                INSERT INTO conversation_messages(seller_id,conversation_id,integration_id,provider_message_id,role,content,occurred_at)
                VALUES (?,?,?,?,'CUSTOMER','test inbound text',NOW())
                """, seller, conversationId, integration, source);
        var claim = claimed();
        assertThat(claim.history()).extracting(ConversationAiTurnService.HistoryMessage::role, ConversationAiTurnService.HistoryMessage::content)
                .containsExactly(tuple("HUMAN", "prior human response"));
    }

    @Test void burstHistoryIncludesSentReplyToPriorSourceEvenWhenItsRowIsNewerThanCurrentSource() {
        jdbc.update("""
                INSERT INTO conversation_messages(seller_id,conversation_id,integration_id,provider_message_id,role,content,occurred_at)
                VALUES (?,?,?,'mid.burst.second','CUSTOMER','second inbound text',NOW())
                """, seller, conversationId, integration);
        var firstClaim = claimed();
        service.sendReply(seller, conversationId, source, firstClaim.requestId(), "first generated reply");
        jdbc.update("""
                INSERT INTO conversation_messages(seller_id,conversation_id,integration_id,provider_message_id,role,content,occurred_at)
                VALUES (?,?,?,'mid.burst.future','CUSTOMER','future inbound text',NOW())
                """, seller, conversationId, integration);
        service.queue(seller, conversationId, "mid.burst.second");
        var second = service.claim(new ConversationAiTurnService.ClaimRequest(seller, conversationId, "mid.burst.second", "AI_HANDLING"));
        assertThat(second.result()).isEqualTo("CLAIMED");
        assertThat(second.history()).extracting(ConversationAiTurnService.HistoryMessage::role, ConversationAiTurnService.HistoryMessage::content)
                .containsExactly(tuple("CUSTOMER", "test inbound text"), tuple("AI", "first generated reply"));
        assertThat(second.message().content()).isEqualTo("second inbound text");
    }

    @Test void queuePublicationFailureRollsBackAndSourceRemainsClaimableOnce() {
        service.queue(seller, conversationId, source);
        @SuppressWarnings("unchecked") StreamOperations<String, Object, Object> stream = mock(StreamOperations.class);
        when(redis.opsForStream()).thenReturn(stream);
        when(stream.add(eq("chat:events"), anyMap())).thenThrow(new IllegalStateException("Temporary Redis failure"));
        service.dispatchQueued();
        assertThat(state()).isEqualTo("QUEUED");
        assertThat(service.claim(request(seller)).result()).isEqualTo("CLAIMED");
        assertThat(service.claim(request(seller)).result()).isEqualTo("SKIPPED");
    }

    @Test void successfulDispatchUsesExactChannelConversationAndSourceIdentity() {
        service.queue(seller, conversationId, source);
        @SuppressWarnings("unchecked") StreamOperations<String, Object, Object> stream = mock(StreamOperations.class);
        when(redis.opsForStream()).thenReturn(stream);
        when(stream.add(eq("chat:events"), anyMap())).thenAnswer(i -> {
            java.util.Map<String, String> fields = i.getArgument(1);
            assertThat(fields).containsEntry("channel", "INSTAGRAM").containsEntry("sellerId", seller.toString())
                    .containsEntry("conversationId", conversationId.toString()).containsEntry("integrationId", integration.toString())
                    .containsEntry("externalParticipantId", "98765432101234567890").containsEntry("messageId", source);
            assertThat(fields).containsEntry("messageType", "text");
            assertThat(fields).doesNotContainKey("senderPhone");
            return RecordId.of("1-0");
        });
        service.dispatchQueued();
        assertThat(state()).isEqualTo("DISPATCHED");
        assertThat(service.claim(request(seller)).result()).isEqualTo("CLAIMED");
    }

    @Test void historicalAttachmentPlaceholderIsUnknownAndCanBeClarifiedOnceWithoutEscalation() {
        jdbc.update("UPDATE conversation_messages SET content=? WHERE conversation_id=? AND role='CUSTOMER'",
                "[Pièce jointe Instagram — consultez Instagram pour la lire]", conversationId);
        service.queue(seller, conversationId, source);
        @SuppressWarnings("unchecked") StreamOperations<String, Object, Object> stream = mock(StreamOperations.class);
        when(redis.opsForStream()).thenReturn(stream);
        when(stream.add(eq("chat:events"), anyMap())).thenAnswer(i -> {
            java.util.Map<String, String> fields = i.getArgument(1);
            assertThat(fields).containsEntry("messageType", "unknown")
                    .containsEntry("sourceKind", "UNKNOWN_EVENT").containsEntry("sourceSubtype", "LEGACY_UNKNOWN");
            return RecordId.of("1-0");
        });
        service.dispatchQueued();
        var claim = service.claim(request(seller));
        assertThat(claim.message().sourceKind()).isEqualTo("UNKNOWN_EVENT");
        assertThat(claim.message().sourceSubtype()).isEqualTo("LEGACY_UNKNOWN");
        service.sendReply(seller, conversationId, source, claim.requestId(), "Synthetic safe clarification", AiReplyMetadata.from("SUCCESS", null));
        service.sendReply(seller, conversationId, source, claim.requestId(), "Duplicate clarification", AiReplyMetadata.from("SUCCESS", null));
        assertThat(state()).isEqualTo("COMPLETED");
        assertThat(jdbc.queryForObject("SELECT status FROM conversations WHERE id=?", String.class, conversationId))
                .isEqualTo("AI_HANDLING");
        verify(sender, times(1)).sendText(any(), any(), anyString(), anyString(), any());
    }

    @Test void auxiliaryMetadataIsSkippedBeforeAdmissionAndCannotExtendTheDebounce() {
        jdbc.update("UPDATE conversation_messages SET source_kind='AUXILIARY_EVENT',source_subtype='REFERRAL',attachment_count=0 WHERE conversation_id=?", conversationId);
        service.queue(seller, conversationId, source);
        assertThat(state()).isEqualTo("SKIPPED");
        UUID request = jdbc.queryForObject("SELECT ai_request_id FROM conversation_messages WHERE conversation_id=?", UUID.class, conversationId);
        var admission = service.admit(new ConversationAiTurnService.AdmissionRequest(seller, conversationId, integration, source, request));
        assertThat(admission.eligible()).isFalse();
        service.dispatchQueued();
        verifyNoInteractions(redis, sender);
        assertThat(jdbc.queryForObject("SELECT status FROM conversations WHERE id=?", String.class, conversationId)).isEqualTo("AI_HANDLING");
    }

    @Test void legacyQueuedNonSemanticBatchCanCompleteWithoutInferenceSendOrEscalation() {
        UUID request = UUID.randomUUID();
        jdbc.update("UPDATE conversation_messages SET source_kind='AUXILIARY_EVENT',source_subtype='REFERRAL',attachment_count=0,ai_processing_status='DISPATCHED',ai_request_id=?,ai_updated_at=NOW() WHERE conversation_id=?", request, conversationId);
        var claim = service.claim(request(seller));
        assertThat(claim.result()).isEqualTo("CLAIMED");
        assertThat(claim.message().sourceKind()).isEqualTo("AUXILIARY_EVENT");
        var completion = new ConversationAiTurnService.CompleteRequest(seller, conversationId, source, claim.requestId(),
                ConversationAiTurnService.CompleteReason.NON_SEMANTIC_ONLY);
        service.complete(completion); service.complete(completion);
        assertThat(state()).isEqualTo("COMPLETED");
        assertThat(jdbc.queryForObject("SELECT status FROM conversations WHERE id=?", String.class, conversationId)).isEqualTo("AI_HANDLING");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM conversation_messages WHERE conversation_id=? AND role='AI'", Long.class, conversationId)).isZero();
        verifyNoInteractions(sender);
    }

    @Test void semanticSourceCannotUseNonSemanticCompletionToConsumeAUserRequest() {
        var claim = claimed();
        assertThatThrownBy(() -> service.complete(new ConversationAiTurnService.CompleteRequest(seller, conversationId, source,
                claim.requestId(), ConversationAiTurnService.CompleteReason.NON_SEMANTIC_ONLY))).isInstanceOf(ResponseStatusException.class);
        assertThat(state()).isEqualTo("GENERATING");
    }

    @Test void staleNonSemanticSourceTerminatesWithoutChangingBusinessStatus() {
        jdbc.update("UPDATE conversation_messages SET source_kind='AUXILIARY_EVENT',source_subtype='REFERRAL',attachment_count=0,ai_processing_status='DISPATCHED',ai_request_id=?,ai_updated_at=NOW()-INTERVAL '10 minutes' WHERE conversation_id=?",
                UUID.randomUUID(), conversationId);
        service.expireStaleTurns();
        assertThat(state()).isEqualTo("SKIPPED");
        assertThat(jdbc.queryForObject("SELECT status FROM conversations WHERE id=?", String.class, conversationId)).isEqualTo("AI_HANDLING");
        verifyNoInteractions(sender);
    }

    @Test void nonSemanticCompletionCannotOverrideHumanTakeoverOrReviveCancelledSources() {
        jdbc.update("UPDATE conversation_messages SET source_kind='AUXILIARY_EVENT',source_subtype='REFERRAL',attachment_count=0,ai_processing_status='DISPATCHED',ai_request_id=?,ai_updated_at=NOW() WHERE conversation_id=?",
                UUID.randomUUID(), conversationId);
        var claim = service.claim(request(seller));
        jdbc.update("UPDATE conversations SET status='HUMAN_TAKEN' WHERE id=?", conversationId);
        service.cancelPending(seller, conversationId);
        service.complete(new ConversationAiTurnService.CompleteRequest(seller, conversationId, source, claim.requestId(),
                ConversationAiTurnService.CompleteReason.NON_SEMANTIC_ONLY));
        assertThat(state()).isEqualTo("SKIPPED");
        assertThat(jdbc.queryForObject("SELECT status FROM conversations WHERE id=?", String.class, conversationId)).isEqualTo("HUMAN_TAKEN");
        verifyNoInteractions(sender);
    }

    @Test void knownMediaAndTextShareOneDurableBatchAndOneAcceptedReply() {
        jdbc.update("UPDATE conversation_messages SET source_kind='SUPPORTED_TEXT',source_subtype='TEXT',attachment_count=0 WHERE conversation_id=?", conversationId);
        jdbc.update("INSERT INTO conversation_messages(seller_id,conversation_id,integration_id,provider_message_id,role,content,occurred_at,source_kind,source_subtype,attachment_count) VALUES (?,?,?,'mid.image','CUSTOMER','[Image Instagram — contenu non analysé]',NOW(),'UNSUPPORTED_MEDIA','IMAGE',1)",
                seller, conversationId, integration);
        queueSources(source, "mid.image");
        var claim = batch(source, "mid.image");
        assertThat(claim.messages()).extracting(ConversationAiTurnService.SourceMessage::sourceKind)
                .containsExactly("SUPPORTED_TEXT", "UNSUPPORTED_MEDIA");
        assertThat(claim.messages().get(1).sourceSubtype()).isEqualTo("IMAGE");
        assertThat(claim.messages().get(1).attachmentCount()).isEqualTo(1);
        service.sendReply(seller, conversationId, source, claim.requestId(), "Synthetic text-only answer", AiReplyMetadata.from("SUCCESS", null));
        assertThat(sourceStates()).containsExactly("COMPLETED", "COMPLETED");
        verify(sender, times(1)).sendText(any(), any(), anyString(), anyString(), any());
        assertThat(batch(source, "mid.image").result()).isEqualTo("SKIPPED");
    }

    @Test void nonSemanticAndUninterpretedRowsCannotContaminateAuthoritativeHistory() {
        jdbc.update("DELETE FROM conversation_messages WHERE conversation_id=?", conversationId);
        Instant prior = Instant.now().minusSeconds(30);
        new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
        messages.insertIfAbsent(seller, conversationId, integration, "prior.text", "CUSTOMER", "Synthetic prior question", prior, null);
        messages.insertIfAbsent(seller, conversationId, integration, "prior.legacy", "CUSTOMER", InstagramSourceMetadata.LEGACY_ATTACHMENT_PLACEHOLDER, prior, null);
        for (String kind : List.of("AUXILIARY_EVENT", "IGNORED_EVENT", "UNKNOWN_EVENT", "UNSUPPORTED_MEDIA")) {
            messages.insertWithSourceMetadata(seller, conversationId, integration, "prior."+kind, "CUSTOMER", "Synthetic nonsemantic label",
                    prior, null, kind, kind.equals("UNSUPPORTED_MEDIA") ? "IMAGE" : "UNKNOWN", 0);
        }
        messages.insertWithSourceMetadata(seller, conversationId, integration, source, "CUSTOMER", "Synthetic current question",
                Instant.now(), null, "SUPPORTED_TEXT", "TEXT", 0);
        });
        var claim = claimed();
        assertThat(claim.history()).extracting(ConversationAiTurnService.HistoryMessage::content).containsExactly("Synthetic prior question");
        assertThat(messages.history(seller, conversationId, Long.MAX_VALUE, PageRequest.of(0, 20))).hasSize(7);
    }

    @Test void migrationAllowsAiButRejectsInvalidDeliveryStateAndDuplicateSource() {
        jdbc.update("""
                INSERT INTO conversation_messages(seller_id,conversation_id,integration_id,provider_message_id,role,content,occurred_at,delivery_status,source_message_id)
                VALUES (?,?,?,'ai.one','AI','test reply',NOW(),'SENDING',?)
                """, seller, conversationId, integration, source);
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO conversation_messages(seller_id,conversation_id,integration_id,provider_message_id,role,content,occurred_at,delivery_status,source_message_id)
                VALUES (?,?,?,'ai.two','AI','duplicate reply',NOW(),'SENDING',?)
                """, seller, conversationId, integration, source)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE conversation_messages SET delivery_status='DELIVERED' WHERE conversation_id=? AND role='AI'", conversationId))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test void abandonedGenerationAndAmbiguousSendingExpireWithoutRegenerationOrResend() {
        var claim = claimed();
        jdbc.update("""
                INSERT INTO conversation_messages(seller_id,conversation_id,integration_id,provider_message_id,
                    role,content,occurred_at,delivery_status,source_message_id,ai_request_id,ai_updated_at)
                VALUES (?,?,?,'ai.ambiguous','AI','preserved ambiguous reply',NOW(),'SENDING',?,?,NOW()-INTERVAL '6 minutes')
                """, seller, conversationId, integration, source, claim.requestId());
        jdbc.update("UPDATE conversation_messages SET ai_updated_at=NOW()-INTERVAL '6 minutes' WHERE conversation_id=? AND role='CUSTOMER'", conversationId);
        service.expireStaleTurns();
        assertThat(state()).isEqualTo("FAILED");
        assertThat(jdbc.queryForMap("SELECT delivery_status,content FROM conversation_messages WHERE conversation_id=? AND role='AI'", conversationId))
                .containsEntry("delivery_status", "FAILED").containsEntry("content", "preserved ambiguous reply");
        assertThat(jdbc.queryForObject("SELECT status FROM conversations WHERE id=?", String.class, conversationId))
                .isEqualTo("REQUIRES_ATTENTION");
        assertThat(service.claim(request(seller)).result()).isEqualTo("SKIPPED");
        service.sendReply(seller, conversationId, source, claim.requestId(), "never send again");
        verifyNoInteractions(sender);
    }

    @Test void expirationNeverOverridesHumanOwnership() {
        claimed();
        jdbc.update("UPDATE conversations SET status='HUMAN_TAKEN' WHERE id=?", conversationId);
        jdbc.update("UPDATE conversation_messages SET ai_updated_at=NOW()-INTERVAL '6 minutes' WHERE conversation_id=?", conversationId);
        service.expireStaleTurns();
        assertThat(state()).isEqualTo("FAILED");
        assertThat(jdbc.queryForObject("SELECT status FROM conversations WHERE id=?", String.class, conversationId))
                .isEqualTo("HUMAN_TAKEN");
        verifyNoInteractions(sender);
    }

    @Test void threeSourcesAreOneDurableOrderedBatchAndOneProviderReply() {
        addSource("mid.batch.b", "second fragment");
        addSource("mid.batch.c", "third fragment");
        queueSources(source, "mid.batch.b", "mid.batch.c");
        var batch = batch("mid.batch.c", source, "mid.batch.b");
        assertThat(batch.result()).isEqualTo("CLAIMED");
        assertThat(batch.sourceMessageId()).isEqualTo(source);
        assertThat(batch.messages()).extracting(ConversationAiTurnService.SourceMessage::id)
                .containsExactly(source, "mid.batch.b", "mid.batch.c");
        assertThat(batch.history()).isEmpty();
        assertThat(jdbc.queryForObject("SELECT COUNT(DISTINCT ai_request_id) FROM conversation_messages WHERE conversation_id=? AND role='CUSTOMER'",
                Integer.class, conversationId)).isEqualTo(1);
        service.sendReply(seller, conversationId, source, batch.requestId(), "one batch reply");
        service.sendReply(seller, conversationId, source, batch.requestId(), "duplicate batch reply");
        assertThat(sourceStates()).containsExactly("COMPLETED", "COMPLETED", "COMPLETED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM conversation_messages WHERE conversation_id=? AND role='AI'",
                Integer.class, conversationId)).isEqualTo(1);
        verify(sender, times(1)).sendText(any(), any(), anyString(), anyString(), any());
        assertThat(batch(source, "mid.batch.b", "mid.batch.c").result()).isEqualTo("SKIPPED");
    }

    @Test void consumedReplayIsExcludedFromFreshBatchAndHistoryRetainsItsSentReply() {
        var prior = claimed();
        service.sendReply(seller, conversationId, source, prior.requestId(), "prior sent reply");
        addSource("mid.new", "new fragment");
        queueSources("mid.new");
        var batch = batch(source, "mid.new");
        assertThat(batch.sourceMessageId()).isEqualTo("mid.new");
        assertThat(batch.messages()).extracting(ConversationAiTurnService.SourceMessage::id).containsExactly("mid.new");
        assertThat(batch.history()).extracting(ConversationAiTurnService.HistoryMessage::role, ConversationAiTurnService.HistoryMessage::content)
                .containsExactly(tuple("CUSTOMER", "test inbound text"), tuple("AI", "prior sent reply"));
    }

    @Test void unknownOrForeignSourceCannotPartiallyClaimTheOwnedBatch() {
        queueSources(source);
        assertThat(batch(source, "missing-source").reason()).isEqualTo("SOURCE_NOT_FOUND");
        assertThat(state()).isEqualTo("QUEUED");
        assertThatThrownBy(() -> service.claimBatch(new ConversationAiTurnService.BatchClaimRequest(
                foreign, conversationId, List.of(source), "AI_HANDLING"))).isInstanceOf(ResponseStatusException.class);
        assertThat(state()).isEqualTo("QUEUED");
    }

    @Test void differentAnchorCannotCreateSecondReplyForTheSameDurableBatch() {
        addSource("mid.batch.b", "second fragment"); queueSources(source, "mid.batch.b");
        var batch = batch(source, "mid.batch.b");
        assertThatThrownBy(() -> service.sendReply(seller, conversationId, "mid.batch.b", batch.requestId(), "forged second anchor"))
                .isInstanceOfSatisfying(ResponseStatusException.class, error ->
                        assertThat(error.getReason()).isEqualTo("INVALID_BATCH_SOURCE_ANCHOR"));
        assertThatThrownBy(() -> service.fail(new ConversationAiTurnService.FailRequest(seller, conversationId,
                "mid.batch.b", batch.requestId(), ConversationAiTurnService.FailureReason.AI_TIMEOUT)))
                .isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(sender);
        assertThat(sourceStates()).containsExactly("GENERATING", "GENERATING");
    }

    @Test void generationFailureTerminatesAllBatchMembersAndReplayCannotGenerate() {
        addSource("mid.batch.b", "second fragment"); queueSources(source, "mid.batch.b");
        var batch = batch(source, "mid.batch.b");
        service.fail(new ConversationAiTurnService.FailRequest(seller, conversationId, source, batch.requestId(),
                ConversationAiTurnService.FailureReason.AI_TIMEOUT));
        assertThat(sourceStates()).containsExactly("FAILED", "FAILED");
        assertThat(batch(source, "mid.batch.b").result()).isEqualTo("SKIPPED");
        verifyNoInteractions(sender);
    }

    @Test void providerFailureTerminatesEverySourceWithoutResend() {
        addSource("mid.batch.b", "second fragment"); queueSources(source, "mid.batch.b");
        var batch = batch(source, "mid.batch.b");
        when(sender.sendText(any(), any(), anyString(), anyString(), any())).thenThrow(new IllegalStateException("Synthetic timeout"));
        service.sendReply(seller, conversationId, source, batch.requestId(), "batch reply");
        service.sendReply(seller, conversationId, source, batch.requestId(), "duplicate reply");
        assertThat(sourceStates()).containsExactly("FAILED", "FAILED");
        verify(sender, times(1)).sendText(any(), any(), anyString(), anyString(), any());
    }

    @Test void cancelThenReleaseNeverReplaysSourcesQueuedBeforeTakeover() {
        addSource("mid.batch.b", "second fragment"); queueSources(source, "mid.batch.b");
        jdbc.update("UPDATE conversations SET status='HUMAN_TAKEN' WHERE id=?", conversationId);
        service.cancelPending(seller, conversationId);
        jdbc.update("UPDATE conversations SET status='AI_HANDLING' WHERE id=?", conversationId);
        assertThat(sourceStates()).containsExactly("SKIPPED", "SKIPPED");
        assertThat(batch(source, "mid.batch.b").result()).isEqualTo("SKIPPED");
        addSource("mid.after.release", "fresh fragment"); queueSources("mid.after.release");
        assertThat(batch("mid.after.release").result()).isEqualTo("CLAIMED");
        verifyNoInteractions(sender);
    }

    @Test void cancelGeneratedBatchThenReleasePreventsStaleReply() {
        addSource("mid.batch.b", "second fragment"); queueSources(source, "mid.batch.b");
        var batch = batch(source, "mid.batch.b");
        service.cancelPending(seller, conversationId);
        service.sendReply(seller, conversationId, source, batch.requestId(), "stale generated reply");
        assertThat(sourceStates()).containsExactly("SKIPPED", "SKIPPED");
        verifyNoInteractions(sender);
    }

    @Test void admissionRequiresOriginalRequestIntegrationFreshnessAndUnconsumedSource() {
        queueSources(source);
        UUID original = jdbc.queryForObject("SELECT ai_request_id FROM conversation_messages WHERE conversation_id=?", UUID.class, conversationId);
        var request = new ConversationAiTurnService.AdmissionRequest(seller, conversationId, integration, source, original);
        assertThat(service.admit(request).eligible()).isTrue();
        assertThat(service.admit(new ConversationAiTurnService.AdmissionRequest(seller, conversationId, UUID.randomUUID(), source, original)).eligible()).isFalse();
        assertThat(service.admit(new ConversationAiTurnService.AdmissionRequest(seller, conversationId, integration, source, UUID.randomUUID())).eligible()).isFalse();
        jdbc.update("UPDATE conversation_messages SET ai_updated_at=NOW()-INTERVAL '6 minutes' WHERE conversation_id=?", conversationId);
        assertThat(service.admit(request).eligible()).isFalse();
        jdbc.update("UPDATE conversation_messages SET ai_updated_at=NOW() WHERE conversation_id=?", conversationId);
        batch(source);
        assertThat(service.admit(request).eligible()).isFalse();
    }

    @Test void expiryTreatsTheDurableBatchAsOneTerminalUnit() {
        addSource("mid.batch.b", "second fragment"); queueSources(source, "mid.batch.b");
        batch(source, "mid.batch.b");
        jdbc.update("UPDATE conversation_messages SET ai_updated_at=NOW()-INTERVAL '6 minutes' WHERE conversation_id=? AND provider_message_id=?", conversationId, source);
        service.expireStaleTurns();
        assertThat(sourceStates()).containsExactly("FAILED", "FAILED");
        verifyNoInteractions(sender);
    }

    @Test void rowLockSerializesTakeoverCancellationAgainstFinalBatchClaim() throws Exception {
        queueSources(source);
        CountDownLatch locked = new CountDownLatch(1), release = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var takeover = executor.submit(() -> new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
                repository.lockBySellerIdAndId(seller, conversationId).orElseThrow();
                locked.countDown();
                try { assertThat(release.await(5, TimeUnit.SECONDS)).isTrue(); }
                catch (InterruptedException error) { throw new IllegalStateException(error); }
                jdbc.update("UPDATE conversations SET status='HUMAN_TAKEN' WHERE id=?", conversationId);
                service.cancelPending(seller, conversationId);
            }));
            assertThat(locked.await(5, TimeUnit.SECONDS)).isTrue();
            var claim = executor.submit(() -> batch(source));
            release.countDown();
            takeover.get(5, TimeUnit.SECONDS);
            assertThat(claim.get(5, TimeUnit.SECONDS).result()).isEqualTo("SKIPPED");
        }
        assertThat(state()).isEqualTo("SKIPPED"); verifyNoInteractions(sender);
    }

    @Test void batchHistoryExcludesAllGroupedSourcesFutureMessagesAndUnsentReplies() {
        var prior = claimed();
        service.sendReply(seller, conversationId, source, prior.requestId(), "prior accepted reply");
        addSource("mid.batch.b", "second fragment"); addSource("mid.batch.c", "third fragment");
        addSource("mid.future", "future fragment");
        jdbc.update("""
                INSERT INTO conversation_messages(seller_id,conversation_id,integration_id,provider_message_id,role,
                    content,occurred_at,delivery_status,source_message_id)
                VALUES (?,?,?,'ai.unsent','AI','unsent fragment',NOW(),'SENDING','mid.older.unsent')
                """, seller, conversationId, integration);
        queueSources("mid.batch.b", "mid.batch.c");
        var batch = batch("mid.batch.b", "mid.batch.c");
        assertThat(batch.history()).extracting(ConversationAiTurnService.HistoryMessage::role, ConversationAiTurnService.HistoryMessage::content)
                .containsExactly(tuple("CUSTOMER", "test inbound text"), tuple("AI", "prior accepted reply"));
        assertThat(batch.messages()).extracting(ConversationAiTurnService.SourceMessage::content)
                .containsExactly("second fragment", "third fragment");
    }

    @Test void disconnectedIntegrationAndStaleSourceCannotGenerateAfterReadmissionDelay() {
        queueSources(source);
        jdbc.update("UPDATE seller_integrations SET status='DISCONNECTED' WHERE id=?", integration);
        assertThat(batch(source).result()).isEqualTo("SKIPPED");
        assertThat(state()).isEqualTo("SKIPPED");
        jdbc.update("UPDATE seller_integrations SET status='CONNECTED' WHERE id=?", integration);
        addSource("mid.stale", "stale fragment"); queueSources("mid.stale");
        jdbc.update("UPDATE conversation_messages SET ai_updated_at=NOW()-INTERVAL '6 minutes' WHERE provider_message_id='mid.stale' AND conversation_id=?", conversationId);
        assertThat(batch("mid.stale").result()).isEqualTo("SKIPPED");
        verifyNoInteractions(sender);
    }

    @Test void canceledReplayCannotEscalateTheFreshAuthoritativeBatchSubset() {
        jdbc.update("UPDATE conversation_messages SET content='human' WHERE conversation_id=? AND role='CUSTOMER'", conversationId);
        queueSources(source);
        service.cancelPending(seller, conversationId);
        addSource("mid.fresh", "Salam"); queueSources("mid.fresh");
        var batch = service.claimBatch(new ConversationAiTurnService.BatchClaimRequest(seller, conversationId,
                List.of(source, "mid.fresh"), "REQUIRES_ATTENTION"));
        assertThat(batch.result()).isEqualTo("CLAIMED");
        assertThat(batch.messages()).extracting(ConversationAiTurnService.SourceMessage::id).containsExactly("mid.fresh");
        assertThat(batch.conversation().status()).isEqualTo("AI_HANDLING");
        assertThat(sourceStates()).containsExactly("SKIPPED", "GENERATING");
        verifyNoInteractions(sender);
    }

    @Test void ambiguousAcceptedBatchRemainsReservedAcrossReplayWithoutSecondProviderAttempt() {
        addSource("mid.batch.b", "second fragment"); queueSources(source, "mid.batch.b");
        var batch = batch(source, "mid.batch.b");
        jdbc.update("""
                INSERT INTO conversation_messages(seller_id,conversation_id,integration_id,provider_message_id,role,content,occurred_at)
                VALUES (?,?,?,'mid.provider.sent','HUMAN','collision fixture',NOW())
                """, seller, conversationId, integration);
        assertThatThrownBy(() -> service.sendReply(seller, conversationId, source, batch.requestId(), "ambiguous batch reply"))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThat(sourceStates()).containsExactly("GENERATING", "GENERATING");
        assertThat(batch(source, "mid.batch.b").result()).isEqualTo("SKIPPED");
        service.sendReply(seller, conversationId, source, batch.requestId(), "never resend");
        verify(sender, times(1)).sendText(any(), any(), anyString(), anyString(), any());
    }

    private void addSource(String id, String content) {
        jdbc.update("""
                INSERT INTO conversation_messages(seller_id,conversation_id,integration_id,provider_message_id,role,content,occurred_at)
                VALUES (?,?,?,?,'CUSTOMER',?,NOW())
                """, seller, conversationId, integration, id, content);
    }
    private void queueSources(String... ids) { for (String id : ids) service.queue(seller, conversationId, id); }
    private ConversationAiTurnService.BatchClaimResponse batch(String... ids) {
        return service.claimBatch(new ConversationAiTurnService.BatchClaimRequest(seller, conversationId, List.of(ids), "AI_HANDLING"));
    }
    private List<String> sourceStates() {
        return jdbc.queryForList("SELECT ai_processing_status FROM conversation_messages WHERE conversation_id=? AND role='CUSTOMER' ORDER BY id", String.class, conversationId);
    }

    private ConversationAiTurnService.ClaimResponse claimed() { service.queue(seller, conversationId, source); return service.claim(request(seller)); }
    private ConversationAiTurnService.ClaimRequest request(UUID owner) {
        return new ConversationAiTurnService.ClaimRequest(owner, conversationId, source, "AI_HANDLING");
    }
    private String state() { return jdbc.queryForObject("SELECT ai_processing_status FROM conversation_messages WHERE conversation_id=? AND role='CUSTOMER'", String.class, conversationId); }
}
