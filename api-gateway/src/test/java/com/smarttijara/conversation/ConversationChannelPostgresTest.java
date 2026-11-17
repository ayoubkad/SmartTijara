package com.smarttijara.conversation;

import static com.smarttijara.testsupport.PgVectorPostgresContainer.create;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verifyNoInteractions;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.auth.SellerRepository;
import com.smarttijara.auth.Seller;
import com.smarttijara.auth.AuthDTOs;
import com.smarttijara.testsupport.TestFlywayPostgresConfiguration;
import com.smarttijara.webhook.EvolutionApiService;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@DataJpaTest
@Testcontainers
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(TestFlywayPostgresConfiguration.class)
class ConversationChannelPostgresTest {
    @Container static final PostgreSQLContainer<?> postgres = create();

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired private ConversationRepository conversations;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactionManager;
    private ConversationService service;
    private UUID sellerId;
    private UUID otherSellerId;
    private final Instant activity = Instant.parse("2026-10-05T10:00:00Z");

    @BeforeEach
    void seedTwoTenantsWithMultiplePagesPerChannel() {
        service = new ConversationService(conversations, mock(SellerRepository.class),
                mock(StringRedisTemplate.class), mock(EvolutionApiService.class), new ObjectMapper());
        sellerId = UUID.randomUUID();
        otherSellerId = UUID.randomUUID();
        seedSeller(sellerId);
        seedSeller(otherSellerId);
        seedChannel(sellerId, "INSTAGRAM", 1000);
        seedChannel(sellerId, "WHATSAPP", 2000);
        seedChannel(otherSellerId, "INSTAGRAM", 3000);
        seedChannel(otherSellerId, "WHATSAPP", 4000);
    }

    @ParameterizedTest
    @ValueSource(strings = {"WHATSAPP", "INSTAGRAM"})
    void filtersBeforePaginationAndUsesStableIdOrderingForTiedActivity(String channel) {
        List<UUID> seen = new ArrayList<>();
        for (int page = 0; page < 3; page++) {
            var result = service.list(sellerId, "ALL", page, 20, channel);
            assertThat(result.getTotalElements()).isEqualTo(60);
            assertThat(result.getTotalPages()).isEqualTo(3);
            assertThat(result.getContent()).hasSize(20).allSatisfy(summary -> {
                assertThat(summary.channel()).isEqualTo(channel);
                assertThat(conversations.findBySellerIdAndId(sellerId, summary.id())).isPresent();
                assertThat(conversations.findBySellerIdAndId(otherSellerId, summary.id())).isEmpty();
                if ("INSTAGRAM".equals(channel)) {
                    assertThat(summary.customerPhone()).isNull();
                    assertThat(summary.providerExternalId()).isNotBlank();
                    assertThat(summary.integrationId()).isNotNull();
                } else {
                    assertThat(summary.customerPhone()).matches("212600\\d{6}");
                    assertThat(summary.providerExternalId()).isNull();
                    assertThat(summary.integrationId()).isNull();
                }
            });
            List<UUID> ids = result.getContent().stream().map(ConversationDTOs.ConversationSummary::id).toList();
            assertThat(service.list(sellerId, "ALL", page, 20, channel).getContent())
                    .extracting(ConversationDTOs.ConversationSummary::id).containsExactlyElementsOf(ids);
            seen.addAll(ids);
        }
        assertThat(seen).hasSize(60).doesNotHaveDuplicates().isSortedAccordingTo(Comparator.reverseOrder());
        assertThat(service.list(sellerId, "ALL", 3, 20, channel).getContent()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"WHATSAPP", "INSTAGRAM"})
    void filtersStatusBeforePaginationAndRetainsPriorityOrdering(String channel) {
        var first = service.list(sellerId, "AI_HANDLING", 0, 20, channel);
        var second = service.list(sellerId, "AI_HANDLING", 1, 20, channel);
        assertThat(first.getTotalElements()).isEqualTo(25);
        assertThat(first.getTotalPages()).isEqualTo(2);
        assertThat(first.getContent()).hasSize(20);
        assertThat(second.getContent()).hasSize(5);
        List<ConversationDTOs.ConversationSummary> combined = new ArrayList<>(first.getContent());
        combined.addAll(second.getContent());
        assertThat(combined).allSatisfy(summary -> {
            assertThat(summary.status()).isEqualTo("AI_HANDLING");
            assertThat(summary.channel()).isEqualTo(channel);
        }).isSortedAccordingTo(Comparator
                .comparingInt(ConversationDTOs.ConversationSummary::priorityScore).reversed()
                .thenComparing(ConversationDTOs.ConversationSummary::lastActivity, Comparator.reverseOrder())
                .thenComparing(ConversationDTOs.ConversationSummary::id, Comparator.reverseOrder()));
        assertThat(combined).extracting(ConversationDTOs.ConversationSummary::id).doesNotHaveDuplicates();
        assertThat(service.list(sellerId, "AI_HANDLING", 1, 20, channel).getContent()).isEqualTo(second.getContent());
    }

    @ParameterizedTest
    @ValueSource(strings = {"WHATSAPP", "INSTAGRAM"})
    void countsMatchChannelFilteredListsAndExcludeOtherTenant(String channel) {
        var counts = service.counts(sellerId, channel);
        assertThat(counts).isEqualTo(new ConversationDTOs.ConversationCounts(60, 3, 25, 25, 5, 2, 0));
        assertThat(counts.all()).isEqualTo(service.list(sellerId, "ALL", 0, 20, channel).getTotalElements());
        assertThat(counts.requiresAttention()).isEqualTo(service.list(sellerId, "REQUIRES_ATTENTION", 0, 20, channel).getTotalElements());
        assertThat(counts.hotLead()).isEqualTo(service.list(sellerId, "HOT_LEAD", 0, 20, channel).getTotalElements());
        assertThat(counts.humanTaken()).isEqualTo(service.list(sellerId, "HUMAN_TAKEN", 0, 20, channel).getTotalElements());
        assertThat(counts.resolved()).isEqualTo(service.list(sellerId, "RESOLVED", 0, 20, channel).getTotalElements());
    }

    @Test
    void omittedChannelKeepsTheMixedListAndCountsForExistingCallers() {
        var result = service.list(sellerId, "ALL", 0, 100);
        assertThat(result.getTotalElements()).isEqualTo(120);
        assertThat(result.getContent()).extracting(ConversationDTOs.ConversationSummary::channel)
                .contains("WHATSAPP", "INSTAGRAM");
        assertThat(service.counts(sellerId)).isEqualTo(new ConversationDTOs.ConversationCounts(120, 6, 50, 50, 10, 4, 0));
        assertThat(service.list(sellerId, "AI_HANDLING", 0, 100).getTotalElements()).isEqualTo(50);
    }

    @Test
    void unknownTenantCannotReadKnownOtherTenantConversationCountsOrPages() {
        var unknownTenant = UUID.randomUUID();
        assertThat(service.list(unknownTenant, "ALL", 0, 20, "INSTAGRAM").getContent()).isEmpty();
        assertThat(service.list(unknownTenant, "ALL", 0, 20, "WHATSAPP").getTotalElements()).isZero();
        assertThat(service.counts(unknownTenant, "INSTAGRAM"))
                .isEqualTo(new ConversationDTOs.ConversationCounts(0, 0, 0, 0, 0, 0, 0));
    }

    @Test
    void emptyChannelHistoryHasZeroCountsWithoutHidingTheOtherPlatform() {
        jdbc.update("DELETE FROM conversations WHERE seller_id=? AND channel='INSTAGRAM'", sellerId);
        assertThat(service.list(sellerId, "ALL", 0, 20, "INSTAGRAM").getContent()).isEmpty();
        assertThat(service.counts(sellerId, "INSTAGRAM").all()).isZero();
        assertThat(service.list(sellerId, "ALL", 0, 20, "WHATSAPP").getTotalElements()).isEqualTo(60);
        assertThat(service.counts(sellerId, "WHATSAPP").all()).isEqualTo(60);
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void committedTakeoverWinsBeforeAiDispatchAndUsesTheSamePostgresLock() {
        var evolution = mock(EvolutionApiService.class);
        var dispatch = connectedService(evolution);
        var transaction = new TransactionTemplate(transactionManager);
        UUID id = new UUID(0, 2000);
        try {
            transaction.executeWithoutResult(tx -> dispatch.takeover(sellerId, id));
            Boolean accepted = dispatch.dispatchWhatsAppAiReply(sellerId,
                    "212600000000", "Reply", null, null, false, id, 0L, AiReplyMetadata.LEGACY, "synthetic-source");
            assertThat(accepted).isFalse();
            verifyNoInteractions(evolution);
            assertThat(jdbc.queryForObject("SELECT status FROM conversations WHERE id=?", String.class, id))
                    .isEqualTo("HUMAN_TAKEN");
        } finally { cleanupCommittedFixtures(); }
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void takeoverWaitsForStartedProviderSendAndReadsItsCommittedPreview() throws Exception {
        var evolution = mock(EvolutionApiService.class);
        var dispatch = connectedService(evolution);
        var enteredProvider = new CountDownLatch(1);
        var releaseProvider = new CountDownLatch(1);
        var attemptedTakeover = new CountDownLatch(1);
        var completedTakeover = new CountDownLatch(1);
        when(evolution.sendTextMessageOnce(sellerId, "212600000000@s.whatsapp.net", "Reply")).thenAnswer(invocation -> {
            enteredProvider.countDown();
            if (!releaseProvider.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Provider fixture release timed out");
            return true;
        });
        var transaction = new TransactionTemplate(transactionManager);
        UUID id = new UUID(0, 2000);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var sending = executor.submit(() -> dispatch.dispatchWhatsAppAiReply(sellerId,
                    "212600000000", "Reply", null, null, false, id, 0L, AiReplyMetadata.LEGACY, "synthetic-source"));
            assertThat(enteredProvider.await(10, TimeUnit.SECONDS)).isTrue();
            var takeover = executor.submit(() -> transaction.execute(tx -> {
                attemptedTakeover.countDown();
                var result = dispatch.takeover(sellerId, id);
                completedTakeover.countDown();
                return result;
            }));
            assertThat(attemptedTakeover.await(10, TimeUnit.SECONDS)).isTrue();
            try { assertThat(completedTakeover.await(100, TimeUnit.MILLISECONDS)).isFalse(); }
            finally { releaseProvider.countDown(); }
            assertThat(sending.get(10, TimeUnit.SECONDS)).isTrue();
            var taken = takeover.get(10, TimeUnit.SECONDS);
            assertThat(taken.status()).isEqualTo("HUMAN_TAKEN");
            assertThat(taken.lastMessage()).isEqualTo("Reply");
            assertThat(taken.lastMessageRole()).isEqualTo("AI");
        } finally {
            releaseProvider.countDown();
            cleanupCommittedFixtures();
        }
    }

    @Test
    void failedReplyMigrationDefaultsLegacyIntentToOrdinaryAndPersistsExplicitNotice() {
        Long id = jdbc.queryForObject("""
                INSERT INTO failed_agent_replies(seller_id,phone,agent_reply,created_at,resolved)
                VALUES (?,'212600000000','Synthetic notice',NOW(),FALSE) RETURNING id
                """, Long.class, sellerId);
        assertThat(jdbc.queryForObject("SELECT escalation_notice FROM failed_agent_replies WHERE id=?", Boolean.class, id)).isFalse();
        jdbc.update("UPDATE failed_agent_replies SET escalation_notice=TRUE WHERE id=?", id);
        assertThat(jdbc.queryForObject("SELECT escalation_notice FROM failed_agent_replies WHERE id=?", Boolean.class, id)).isTrue();
    }

    @Test
    void failedReplyEpochMigrationPreservesLegacyNullsAndEnforcesAnOwnershipTuple() {
        Long id = jdbc.queryForObject("""
                INSERT INTO failed_agent_replies(seller_id,phone,agent_reply,created_at,resolved)
                VALUES (?,'212600000000','Synthetic guarded reply',NOW(),FALSE) RETURNING id
                """, Long.class, sellerId);
        assertThat(jdbc.queryForMap("SELECT ai_conversation_id,ai_epoch FROM failed_agent_replies WHERE id=?", id))
                .containsEntry("ai_conversation_id", null).containsEntry("ai_epoch", null);
        UUID conversation = new UUID(0, 2000);
        jdbc.update("UPDATE failed_agent_replies SET ai_conversation_id=?,ai_epoch=3 WHERE id=?", conversation, id);
        assertThat(jdbc.queryForMap("SELECT ai_conversation_id,ai_epoch FROM failed_agent_replies WHERE id=?", id))
                .containsEntry("ai_conversation_id", conversation).containsEntry("ai_epoch", 3L);
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void ingressCapturesItsEpochBeforeTakeoverCanAcquireTheSameOwnedRowLock() throws Exception {
        var redis = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked") var values = (org.springframework.data.redis.core.ValueOperations<String, String>)
                mock(org.springframework.data.redis.core.ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        AtomicLong epoch = new AtomicLong();
        CountDownLatch epochRead = new CountDownLatch(1), releaseRead = new CountDownLatch(1), takeoverDone = new CountDownLatch(1);
        UUID id = new UUID(0, 2000);
        when(values.get(ConversationService.whatsAppAiEpochKey(sellerId, id))).thenAnswer(invocation -> {
            long captured = epoch.get();
            epochRead.countDown();
            if (!releaseRead.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Epoch fixture timed out");
            return Long.toString(captured);
        });
        when(redis.execute(org.mockito.ArgumentMatchers.any(org.springframework.data.redis.core.script.RedisScript.class),
                org.mockito.ArgumentMatchers.anyList())).thenAnswer(invocation -> epoch.incrementAndGet());
        when(redis.execute(org.mockito.ArgumentMatchers.any(org.springframework.data.redis.core.script.RedisScript.class),
                org.mockito.ArgumentMatchers.anyList(), org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString()))
                .thenAnswer(invocation -> invocation.getArgument(2));
        when(redis.execute(org.mockito.ArgumentMatchers.any(org.springframework.data.redis.core.script.RedisScript.class),
                org.mockito.ArgumentMatchers.anyList(), org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString())).thenReturn(1L);
        var evolution = mock(EvolutionApiService.class);
        var dispatch = new ConversationService(conversations, mock(SellerRepository.class), redis, evolution, new ObjectMapper());
        wireDurableDispatch(dispatch);
        var history = new ConversationHistoryService(dispatch, redis);
        var transaction = new TransactionTemplate(transactionManager);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var ingress = executor.submit(() -> transaction.execute(tx -> history.recordIncomingMessage(sellerId,
                    "212600000000", null, "Synthetic inbound", "AI_HANDLING", "synthetic-new-source")));
            assertThat(epochRead.await(5, TimeUnit.SECONDS)).isTrue();
            var takeover = executor.submit(() -> transaction.execute(tx -> {
                var result = dispatch.takeover(sellerId, id); takeoverDone.countDown(); return result;
            }));
            try { assertThat(takeoverDone.await(100, TimeUnit.MILLISECONDS)).isFalse(); }
            finally { releaseRead.countDown(); }
            var routed = ingress.get(5, TimeUnit.SECONDS);
            assertThat(routed.conversationId()).isEqualTo(id);
            assertThat(routed.aiEpoch()).isZero();
            assertThat(takeover.get(5, TimeUnit.SECONDS).status()).isEqualTo("HUMAN_TAKEN");
            assertThat(epoch.get()).isEqualTo(1);
            Boolean oldReplyAccepted = dispatch.dispatchWhatsAppAiReply(sellerId, "212600000000", "Old reply",
                    null, null, false, id, routed.aiEpoch(), AiReplyMetadata.LEGACY, "synthetic-new-source");
            assertThat(oldReplyAccepted).isFalse();
            assertThat(jdbc.queryForObject("SELECT last_message FROM conversations WHERE id=?", String.class, id))
                    .isEqualTo("Synthetic inbound");
            verifyNoInteractions(evolution);
        } finally { releaseRead.countDown(); cleanupCommittedFixtures(); }
    }

    private ConversationService connectedService(EvolutionApiService evolution) {
        var sellers = mock(SellerRepository.class);
        var owner = new Seller();
        owner.setWhatsAppStatus(AuthDTOs.WhatsAppProvisioningStatus.READY);
        when(sellers.findById(sellerId)).thenReturn(Optional.of(owner));
        var redis = mock(StringRedisTemplate.class);
        when(redis.execute(org.mockito.ArgumentMatchers.any(org.springframework.data.redis.core.script.RedisScript.class),
                org.mockito.ArgumentMatchers.anyList())).thenReturn(1L);
        var values = mock(org.springframework.data.redis.core.ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.get(org.mockito.ArgumentMatchers.anyString())).thenReturn("0");
        var dispatch = new ConversationService(conversations, sellers, redis, evolution, new ObjectMapper());
        wireDurableDispatch(dispatch);
        return dispatch;
    }

    private void wireDurableDispatch(ConversationService dispatch) {
        dispatch.setWhatsAppOutboundPersistence(jdbc, transactionManager);
        var purchases = mock(com.smarttijara.order.WhatsAppPurchaseService.class);
        when(purchases.replyCurrent(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.anyString())).thenReturn(true);
        dispatch.setWhatsAppPurchases(purchases);
    }

    private void cleanupCommittedFixtures() {
        jdbc.update("DELETE FROM conversations WHERE seller_id IN (?,?)", sellerId, otherSellerId);
        jdbc.update("DELETE FROM seller_integrations WHERE seller_id IN (?,?)", sellerId, otherSellerId);
        jdbc.update("DELETE FROM sellers WHERE id IN (?,?)", sellerId, otherSellerId);
    }

    private void seedSeller(UUID id) {
        jdbc.update("INSERT INTO sellers(id,name,email,password,created_at,updated_at) VALUES (?,'Channel fixture',?,'fixture-hash',NOW(),NOW())",
                id, id + "@example.test");
    }

    private void seedChannel(UUID owner, String channel, int idBase) {
        UUID integrationId = null;
        if ("INSTAGRAM".equals(channel)) {
            integrationId = UUID.randomUUID();
            jdbc.update("INSERT INTO seller_integrations(id,seller_id,provider,provider_account_id,status) VALUES (?,?,'INSTAGRAM',?,'CONNECTED')",
                    integrationId, owner, integrationId.toString());
        }
        for (int index = 0; index < 60; index++) {
            String status = index < 25 ? "AI_HANDLING" : index < 50 ? "HOT_LEAD"
                    : index < 55 ? "HUMAN_TAKEN" : index < 58 ? "REQUIRES_ATTENTION" : "RESOLVED";
            jdbc.update("""
                    INSERT INTO conversations(id,seller_id,channel,customer_phone,integration_id,provider_external_id,
                        customer_name,status,priority_score,last_activity,created_at,updated_at)
                    VALUES (?,?,?,?,?,?,'Synthetic client',?,?,?,NOW(),NOW())
                    """, new UUID(0, idBase + index), owner, channel,
                    "WHATSAPP".equals(channel) ? String.format("212600%06d", index) : null,
                    integrationId, "INSTAGRAM".equals(channel) ? "1784140000" + index : null,
                    status, index % 3, java.sql.Timestamp.from(activity));
        }
    }
}
