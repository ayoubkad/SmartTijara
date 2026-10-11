package com.smarttijara.conversation;

import static com.smarttijara.testsupport.PgVectorPostgresContainer.create;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.smarttijara.auth.SellerRepository;
import com.smarttijara.instagram.InstagramProperties;
import com.smarttijara.testsupport.TestFlywayPostgresConfiguration;
import com.smarttijara.webhook.EvolutionApiService;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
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

/** Real SQL boundary tests; every account, message and identity here is synthetic. */
@DataJpaTest
@Testcontainers
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(TestFlywayPostgresConfiguration.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class InstagramAiContextPostgresTest {
    @Container static final PostgreSQLContainer<?> postgres = create();
    @DynamicPropertySource static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }
    @Autowired private ConversationRepository repository;
    @Autowired private ConversationMessageRepository messages;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactions;
    private final Instant base = Instant.parse("2026-10-01T10:00:00Z");
    private final UUID seller = UUID.randomUUID(), otherSeller = UUID.randomUUID();
    private final UUID integration = UUID.randomUUID(), otherIntegration = UUID.randomUUID();
    private final UUID conversation = UUID.randomUUID(), sibling = UUID.randomUUID(), foreign = UUID.randomUUID(), whatsapp = UUID.randomUUID();
    private final ConversationService conversations = mock(ConversationService.class);
    private final InstagramMessagingGateway sender = mock(InstagramMessagingGateway.class);
    private ConversationAiTurnService service;

    @BeforeEach void seed() {
        for (UUID owner : List.of(seller, otherSeller)) jdbc.update("""
                INSERT INTO sellers(id,name,email,password,created_at,updated_at)
                VALUES (?,'Synthetic context seller',?,'test-hash',NOW(),NOW())
                """, owner, owner + "@example.test");
        addIntegration(integration, seller); addIntegration(otherIntegration, otherSeller);
        addConversation(conversation, seller, integration, "10001");
        addConversation(sibling, seller, integration, "10002");
        addConversation(foreign, otherSeller, otherIntegration, "10001");
        jdbc.update("""
                INSERT INTO conversations(id,seller_id,channel,customer_phone,status,priority_score,last_activity,created_at,updated_at)
                VALUES (?,?,'WHATSAPP','212600000000','AI_HANDLING',0,NOW(),NOW(),NOW())
                """, whatsapp, seller);
        var properties = new InstagramProperties(); properties.setEnabled(true);
        service = new ConversationAiTurnService(jdbc, repository, conversations, sender, mock(StringRedisTemplate.class),
                Clock.fixed(Instant.now(), ZoneOffset.UTC), properties, transactions);
        when(sender.sendText(any(), any(), anyString(), anyString(), any())).thenReturn("synthetic.accepted.reply");
    }

    @AfterEach void cleanup() {
        jdbc.update("DELETE FROM conversations WHERE seller_id IN (?,?)", seller, otherSeller);
        jdbc.update("DELETE FROM seller_integrations WHERE seller_id IN (?,?)", seller, otherSeller);
        jdbc.update("DELETE FROM sellers WHERE id IN (?,?)", seller, otherSeller);
    }

    @Test void delayedHistoryIsChronologicalAndFutureTimestampBeforeAnchorIsExcluded() {
        add("prior-newer", "CUSTOMER", "product-newer", 20, null, null);
        add("prior-older", "HUMAN", "product-older", 10, null, null);
        add("future-customer", "CUSTOMER", "future-customer", 40, null, null);
        add("future-human", "HUMAN", "future-human", 50, null, null);
        add("current", "CUSTOMER", "current-question", 30, null, null);
        var claim = claim("current");
        assertThat(claim.history()).extracting(ConversationAiTurnService.HistoryMessage::content)
                .containsExactly("product-older", "product-newer");
        assertThat(claim.history()).extracting(ConversationAiTurnService.HistoryMessage::createdAt)
                .containsExactly(base.plusSeconds(10), base.plusSeconds(20));
    }

    @Test void unsentHumanAndAiRepliesAreExcludedWhileAcceptedAndLegacyHumansRemain() {
        for (String id : List.of("prior-sent", "prior-failed", "prior-sending"))
            add(id, "CUSTOMER", id, 1, null, null);
        add("human-failed", "HUMAN", "human-failed", 2, "FAILED", null);
        add("human-sending", "HUMAN", "human-sending", 3, "SENDING", null);
        add("human-legacy", "HUMAN", "human-legacy", 4, null, null);
        add("human-sent", "HUMAN", "human-sent", 5, "SENT", null);
        add("ai-failed", "AI", "ai-failed", 6, "FAILED", "prior-failed");
        add("ai-sending", "AI", "ai-sending", 7, "SENDING", "prior-sending");
        add("ai-sent", "AI", "ai-sent", 8, "SENT", "prior-sent");
        add("current", "CUSTOMER", "current-question", 9, null, null);
        assertThat(claim("current").history()).extracting(ConversationAiTurnService.HistoryMessage::content)
                .containsExactly("prior-sent", "prior-failed", "prior-sending", "human-legacy", "human-sent", "ai-sent");
    }

    @Test void acceptedPriorAiReplyRemainsEvenWhenInsertedAndTimestampedAfterCurrentSource() {
        add("prior", "CUSTOMER", "prior-product", 1, null, null);
        add("current", "CUSTOMER", "current-question", 2, null, null);
        add("prior-ai", "AI", "accepted-prior-answer", 3, "SENT", "prior");
        add("future", "CUSTOMER", "future-turn", 4, null, null);
        var claim = claim("current");
        assertThat(claim.history()).extracting(ConversationAiTurnService.HistoryMessage::content)
                .containsExactly("prior-product", "accepted-prior-answer");
        assertThat(claim.history().get(1).createdAt()).isAfter(claim.messages().get(0).createdAt());
    }

    @Test void priorAcceptedAiAfterCurrentSourceIsKeptButFutureAiAfterClaimTimeIsExcluded() {
        add("prior-a", "CUSTOMER", "prior-a", 1, null, null);
        add("prior-b", "CUSTOMER", "prior-b", 1, null, null);
        add("current", "CUSTOMER", "current-question", 2, null, null);
        add("late-accepted-ai", "AI", "accepted-before-claim", 3, "SENT", "prior-a");
        add("future-ai", "AI", "future-after-claim", 11, "SENT", "prior-b");
        var properties = new InstagramProperties(); properties.setEnabled(true);
        service = new ConversationAiTurnService(jdbc, repository, conversations, sender, mock(StringRedisTemplate.class),
                Clock.fixed(base.plusSeconds(10), ZoneOffset.UTC), properties, transactions);
        assertThat(claim("current").history()).extracting(ConversationAiTurnService.HistoryMessage::content)
                .containsExactly("prior-a", "prior-b", "accepted-before-claim");
    }

    @Test void simultaneousHistoryUsesStableIdTieBreakAndCurrentFragmentsAppearOnlyOnce() {
        add("prior-customer", "CUSTOMER", "prior-product", 1, null, null);
        add("prior-human", "HUMAN", "prior-merchant", 1, null, null);
        add("current-a", "CUSTOMER", "Salam", 1, null, null);
        add("current-b", "CUSTOMER", "bghit pantalon", 1, null, null);
        add("current-c", "CUSTOMER", "noir", 1, null, null);
        add("current-d", "CUSTOMER", "taille 32", 1, null, null);
        add("later", "CUSTOMER", "future-turn", 1, null, null);
        var claim = claim("current-d", "current-b", "current-a", "current-c");
        assertThat(claim.history()).extracting(ConversationAiTurnService.HistoryMessage::content)
                .containsExactly("prior-product", "prior-merchant");
        assertThat(claim.messages()).extracting(ConversationAiTurnService.SourceMessage::content)
                .containsExactly("Salam", "bghit pantalon", "noir", "taille 32");
        assertThat(claim.sourceMessageId()).isEqualTo("current-a");
    }

    @Test void outOfOrderSourcesUseProviderTimeWithoutChangingDurableCanonicalAnchor() {
        add("first-inserted", "CUSTOMER", "last-fragment", 5, null, null);
        add("second-inserted", "CUSTOMER", "first-fragment", 1, null, null);
        add("third-inserted", "CUSTOMER", "middle-fragment", 3, null, null);
        var claim = claim("third-inserted", "first-inserted", "second-inserted");
        assertThat(claim.messages()).extracting(ConversationAiTurnService.SourceMessage::id)
                .containsExactly("second-inserted", "third-inserted", "first-inserted");
        assertThat(claim.sourceMessageId()).isEqualTo("first-inserted");
        assertThat(claim.history()).isEmpty();
        service.sendReply(seller, conversation, claim.sourceMessageId(), claim.requestId(), "one synthetic reply");
        assertThat(jdbc.queryForObject("SELECT source_message_id FROM conversation_messages WHERE conversation_id=? AND role='AI'", String.class, conversation))
                .isEqualTo("first-inserted");
        assertThat(jdbc.queryForList("SELECT ai_processing_status FROM conversation_messages WHERE conversation_id=? AND role='CUSTOMER'", String.class, conversation))
                .containsOnly("COMPLETED");
        verify(sender, times(1)).sendText(any(), any(), anyString(), anyString(), any());
    }

    @Test void historyCutoffUsesOldestBatchTimestampInsteadOfCanonicalAnchorTimestamp() {
        add("before-all", "CUSTOMER", "older-context", 1, null, null);
        add("between-times", "HUMAN", "future-relative-to-earliest-fragment", 3, null, null);
        add("first-inserted", "CUSTOMER", "later-fragment", 5, null, null);
        add("older-inserted-last", "CUSTOMER", "earlier-fragment", 2, null, null);
        var claim = claim("first-inserted", "older-inserted-last");
        assertThat(claim.history()).extracting(ConversationAiTurnService.HistoryMessage::content).containsExactly("older-context");
        assertThat(claim.messages()).extracting(ConversationAiTurnService.SourceMessage::content)
                .containsExactly("earlier-fragment", "later-fragment");
    }

    @Test void longConversationKeepsOnlyTwentyMostRecentEligibleMessagesInChronologicalOrder() {
        for (int seconds = 40; seconds >= 1; seconds--)
            add("history-" + seconds, "CUSTOMER", "fact-" + seconds, seconds, null, null);
        add("current", "CUSTOMER", "current-question", 41, null, null);
        var history = claim("current").history();
        assertThat(history).hasSize(20);
        assertThat(history).extracting(ConversationAiTurnService.HistoryMessage::content)
                .containsExactly(java.util.stream.IntStream.rangeClosed(21, 40).mapToObj(i -> "fact-" + i).toArray(String[]::new));
        assertThat(history.get(0).createdAt()).isEqualTo(base.plusSeconds(21));
        assertThat(history.get(19).createdAt()).isEqualTo(base.plusSeconds(40));
    }

    @Test void currentCheckoutIntakeRetainsCustomerFactsOlderThanNormalWindowWithoutFutureOrForeignMessages() {
        add("old-before-intake", "CUSTOMER", "do-not-reuse-old-checkout", 1, null, null);
        add("intake", "CUSTOMER", "synthetic current purchase and delivery city", 2, null, null);
        for (int i = 3; i <= 32; i++) add("intake-" + i, "CUSTOMER", "current-fact-" + i, i, null, null);
        add("future", "CUSTOMER", "do-not-include-future", 50, null, null);
        add("unknown", "CUSTOMER", "do-not-include-unknown", 33, null, null);
        jdbc.update("UPDATE conversation_messages SET source_kind='UNKNOWN_EVENT',source_subtype='UNKNOWN' WHERE conversation_id=? AND provider_message_id='unknown'", conversation);
        addFor(seller, sibling, integration, "sibling-intake", "do-not-include-sibling", 3);
        persistIntake("intake", null, Instant.now().minusSeconds(1), 7);
        add("current", "CUSTOMER", "current question", 40, null, null);
        var turn = claim("current");
        assertThat(turn.history()).hasSize(20);
        assertThat(turn.history()).extracting(ConversationAiTurnService.HistoryMessage::content)
                .doesNotContain("synthetic current purchase and delivery city");
        assertThat(turn.checkoutIntakeHistory()).hasSize(31);
        assertThat(turn.checkoutIntakeHistory()).extracting(ConversationAiTurnService.HistoryMessage::content)
                .contains("synthetic current purchase and delivery city")
                .doesNotContain("do-not-reuse-old-checkout", "do-not-include-future", "do-not-include-sibling",
                        "do-not-include-unknown", "current question");
        assertThat(turn.checkoutIntakeHistory()).extracting(ConversationAiTurnService.HistoryMessage::role).containsOnly("CUSTOMER");
    }

    @Test void cancelledExpiredOrReplacedIntakeNeverLeaksPreviousDeliveryFacts() {
        add("intake", "CUSTOMER", "synthetic private intake fact", 1, null, null);
        persistIntake("intake", Instant.now().minusSeconds(1), Instant.now().minusSeconds(2), 7);
        add("current-a", "CUSTOMER", "new question", 2, null, null);
        assertThat(claim("current-a").checkoutIntakeHistory()).isEmpty();
        persistIntake("intake", null, Instant.now().minusSeconds(25 * 3600), 7);
        add("current-b", "CUSTOMER", "new question", 3, null, null);
        assertThat(claim("current-b").checkoutIntakeHistory()).isEmpty();
        persistIntake("intake", null, Instant.now().minusSeconds(1), 7);
        jdbc.update("UPDATE seller_integrations SET connection_generation=8 WHERE id=?", integration);
        add("current-c", "CUSTOMER", "new question", 4, null, null);
        assertThat(claim("current-c").checkoutIntakeHistory()).isEmpty();
    }

    @Test void intakeContextIsBoundedAndIncludesOnlyPreviouslyPersistedCustomerStatements() {
        for (int i = 1; i <= 3; i++) add("large-" + i, "CUSTOMER", "x".repeat(4000), i, null, null);
        persistIntake("large-1", null, Instant.now().minusSeconds(1), 7);
        add("current", "CUSTOMER", "current question", 4, null, null);
        var intake = claim("current").checkoutIntakeHistory();
        assertThat(intake).hasSize(2);
        assertThat(intake.stream().mapToInt(message -> message.content().length()).sum()).isEqualTo(8000);
    }

    private void persistIntake(String source, Instant cancelled, Instant created, long generation) {
        Long id = jdbc.queryForObject("SELECT id FROM conversation_messages WHERE conversation_id=? AND provider_message_id=?", Long.class, conversation, source);
        jdbc.update("UPDATE seller_integrations SET connection_generation=?,token_expires_at=NOW()+INTERVAL '1 day' WHERE id=?", generation, integration);
        jdbc.update("""
                UPDATE conversations SET checkout_context=jsonb_build_object(
                    'intakeStart',?::bigint,'integrationId',?::text,'generation',?::bigint,
                    'createdAt',?::text,'cancelledAt',?::text,'orderId',NULL) WHERE id=?
                """, id, integration.toString(), generation, created.toString(), cancelled == null ? null : cancelled.toString(), conversation);
    }

    @Test void contextCannotCrossSellerConversationIntegrationOrWhatsAppBoundaries() {
        add("prior-own", "CUSTOMER", "product-X", 1, null, null);
        addFor(seller, sibling, integration, "sibling-message", "product-Y", 1);
        addFor(otherSeller, foreign, otherIntegration, "foreign-message", "product-Z", 1);
        add("current", "CUSTOMER", "current-own-question", 2, null, null);
        var own = claim("current");
        assertThat(own.history()).extracting(ConversationAiTurnService.HistoryMessage::content).containsExactly("product-X");
        assertThat(own.conversation().channel()).isEqualTo("INSTAGRAM");
        assertThat(own.conversation().customerPhone()).isNull();
        assertThatThrownBy(() -> service.claimBatch(new ConversationAiTurnService.BatchClaimRequest(otherSeller, conversation, List.of("current"), "AI_HANDLING")))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> service.claimBatch(new ConversationAiTurnService.BatchClaimRequest(seller, whatsapp, List.of("current"), "AI_HANDLING")))
                .isInstanceOf(ResponseStatusException.class);
        service.queue(seller, sibling, "sibling-message");
        var other = service.claimBatch(new ConversationAiTurnService.BatchClaimRequest(seller, sibling, List.of("sibling-message"), "AI_HANDLING"));
        assertThat(other.history()).isEmpty();
        assertThat(other.messages()).extracting(ConversationAiTurnService.SourceMessage::content).containsExactly("product-Y");
    }

    @Test void realTakeoverHumanSendAndReleasePreserveHistoryWithoutReplayingCanceledSource() {
        var redis = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked") StreamOperations<String, Object, Object> stream = mock(StreamOperations.class);
        when(redis.opsForStream()).thenReturn(stream);
        when(stream.add(anyString(), anyMap())).thenReturn(RecordId.of("1-0"));
        var evolution = mock(EvolutionApiService.class);
        var actualConversations = new ConversationService(repository, mock(SellerRepository.class), redis, evolution,
                new ObjectMapper().registerModule(new JavaTimeModule()));
        actualConversations.setInstagramSupport(messages, sender);
        var properties = new InstagramProperties(); properties.setEnabled(true);
        service = new ConversationAiTurnService(jdbc, repository, actualConversations, sender, redis,
                Clock.systemUTC(), properties, transactions);
        actualConversations.setProviderAiSupport(service);
        var transaction = new TransactionTemplate(transactions);

        add("prior", "CUSTOMER", "synthetic stock question", 1, null, null);
        var prior = claim("prior");
        service.sendReply(seller, conversation, prior.sourceMessageId(), prior.requestId(), "synthetic AI answer");
        addCustomerAt("canceled", "older received customer message", Instant.now());
        service.queue(seller, conversation, "canceled");
        transaction.executeWithoutResult(tx -> actualConversations.takeover(seller, conversation));
        when(sender.sendText(eq(seller), eq(integration), anyString(), eq("two synthetic units"), any()))
                .thenReturn("synthetic.accepted.human");
        transaction.executeWithoutResult(tx -> actualConversations.sendMessage(seller, conversation, "two synthetic units", "synthetic-human-correlation"));
        transaction.executeWithoutResult(tx -> actualConversations.release(seller, conversation));
        addCustomerAt("current", "one synthetic unit question", Instant.now().plusSeconds(1));

        var current = claim("canceled", "current");
        assertThat(current.history()).extracting(ConversationAiTurnService.HistoryMessage::role, ConversationAiTurnService.HistoryMessage::content)
                .containsExactly(tuple("CUSTOMER", "synthetic stock question"), tuple("AI", "synthetic AI answer"),
                        tuple("CUSTOMER", "older received customer message"), tuple("HUMAN", "two synthetic units"));
        assertThat(current.messages()).extracting(ConversationAiTurnService.SourceMessage::id).containsExactly("current");
        assertThat(current.conversation().status()).isEqualTo("AI_HANDLING");
        assertThat(jdbc.queryForObject("SELECT ai_processing_status FROM conversation_messages WHERE conversation_id=? AND provider_message_id='canceled'", String.class, conversation))
                .isEqualTo("SKIPPED");
        assertThat(jdbc.queryForObject("SELECT delivery_status FROM conversation_messages WHERE conversation_id=? AND provider_message_id='synthetic.accepted.human'", String.class, conversation))
                .isNull(); // Legacy HUMAN NULL denotes the existing persist-only-after-provider contract.
        verify(sender, times(2)).sendText(any(), any(), anyString(), anyString(), any());
        verifyNoInteractions(evolution);
    }

    private void addIntegration(UUID id, UUID owner) {
        jdbc.update("INSERT INTO seller_integrations(id,seller_id,provider,provider_account_id,status) VALUES (?,?,'INSTAGRAM',?,'CONNECTED')", id, owner, id.toString());
    }
    private void addConversation(UUID id, UUID owner, UUID connection, String externalId) {
        jdbc.update("""
                INSERT INTO conversations(id,seller_id,channel,integration_id,provider_external_id,status,priority_score,last_activity,last_customer_message_at,created_at,updated_at)
                VALUES (?,?,'INSTAGRAM',?,?,'AI_HANDLING',0,NOW(),NOW(),NOW(),NOW())
                """, id, owner, connection, externalId);
    }
    private void add(String id, String role, String content, int seconds, String deliveryStatus, String sourceId) {
        jdbc.update("""
                INSERT INTO conversation_messages(seller_id,conversation_id,integration_id,provider_message_id,role,content,occurred_at,delivery_status,source_message_id)
                VALUES (?,?,?,?,?,?,?,?,?)
                """, seller, conversation, integration, id, role, content, Timestamp.from(base.plusSeconds(seconds)), deliveryStatus, sourceId);
    }
    private void addFor(UUID owner, UUID thread, UUID connection, String id, String content, int seconds) {
        jdbc.update("INSERT INTO conversation_messages(seller_id,conversation_id,integration_id,provider_message_id,role,content,occurred_at) VALUES (?,?,?,?,'CUSTOMER',?,?)",
                owner, thread, connection, id, content, Timestamp.from(base.plusSeconds(seconds)));
    }
    private void addCustomerAt(String id, String content, Instant at) {
        jdbc.update("INSERT INTO conversation_messages(seller_id,conversation_id,integration_id,provider_message_id,role,content,occurred_at) VALUES (?,?,?,?,'CUSTOMER',?,?)",
                seller, conversation, integration, id, content, Timestamp.from(at));
    }
    private ConversationAiTurnService.BatchClaimResponse claim(String... ids) {
        for (String id : ids) service.queue(seller, conversation, id);
        return service.claimBatch(new ConversationAiTurnService.BatchClaimRequest(seller, conversation, List.of(ids), "AI_HANDLING"));
    }
}
