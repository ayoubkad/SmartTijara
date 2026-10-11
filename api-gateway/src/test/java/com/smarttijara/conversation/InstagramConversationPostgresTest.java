package com.smarttijara.conversation;

import static com.smarttijara.testsupport.PgVectorPostgresContainer.create;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.smarttijara.testsupport.TestFlywayPostgresConfiguration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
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
class InstagramConversationPostgresTest {
    @Container static final PostgreSQLContainer<?> postgres = create();

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired private ConversationRepository conversations;
    @Autowired private ConversationMessageRepository messages;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactionManager;
    private UUID sellerId;
    private UUID otherSellerId;
    private UUID integrationId;
    private UUID otherIntegrationId;
    private UUID conversationId;
    private final Instant occurredAt = Instant.parse("2026-10-03T10:00:00Z");

    @BeforeEach
    void seedOwners() {
        sellerId = UUID.randomUUID();
        otherSellerId = UUID.randomUUID();
        integrationId = UUID.randomUUID();
        otherIntegrationId = UUID.randomUUID();
        conversationId = UUID.randomUUID();
        seedSeller(sellerId);
        seedSeller(otherSellerId);
        seedIntegration(integrationId, sellerId);
        seedIntegration(otherIntegrationId, otherSellerId);
    }

    @Test
    void providerConversationIsTenantScopedAndNeverNormalizesSenderIntoAPhone() {
        assertThat(conversations.insertProviderConversation(conversationId, otherSellerId, integrationId,
                "17841400000123456", occurredAt)).isZero();
        assertThat(conversations.insertProviderConversation(conversationId, sellerId, integrationId,
                "17841400000123456", occurredAt)).isEqualTo(1);
        assertThat(conversations.insertProviderConversation(UUID.randomUUID(), sellerId, integrationId,
                "17841400000123456", occurredAt)).isZero();

        var stored = conversations.findBySellerIdAndIntegrationIdAndChannelAndProviderExternalId(
                sellerId, integrationId, "INSTAGRAM", "17841400000123456").orElseThrow();
        assertThat(stored.getCustomerPhone()).isNull();
        assertThat(stored.getProviderExternalId()).isEqualTo("17841400000123456");
        assertThat(stored.getStatus()).isEqualTo(MessageClassifier.AI_HANDLING);
        assertThat(conversations.findBySellerIdAndId(otherSellerId, conversationId)).isEmpty();
    }

    @Test
    void sqlDedupSurvivesAnOldReplayAndHistoryIsOwnedBySellerAndConversation() {
        conversations.insertProviderConversation(conversationId, sellerId, integrationId, "17841400000123456", occurredAt);
        Instant oldTimestamp = occurredAt.minusSeconds(90 * 24 * 3600);
        assertThat(messages.insertIfAbsent(sellerId, conversationId, integrationId, "mid.durable", "CUSTOMER",
                "Original", oldTimestamp, null)).isEqualTo(1);
        assertThat(messages.insertIfAbsent(sellerId, conversationId, integrationId, "mid.durable", "CUSTOMER",
                "Replay changed content", occurredAt, null)).isZero();

        var history = messages.history(sellerId, conversationId, Long.MAX_VALUE, PageRequest.of(0, 20));
        assertThat(history).hasSize(1);
        assertThat(history.get(0).getContent()).isEqualTo("Original");
        assertThat(history.get(0).getOccurredAt()).isEqualTo(oldTimestamp);
        assertThat(messages.history(otherSellerId, conversationId, Long.MAX_VALUE, PageRequest.of(0, 20))).isEmpty();
    }

    @Test
    void databaseForeignKeyRejectsMessageWithAnotherSellerEvenWhenIdsAreKnown() {
        conversations.insertProviderConversation(conversationId, sellerId, integrationId, "17841400000123456", occurredAt);

        assertThatThrownBy(() -> messages.insertIfAbsent(otherSellerId, conversationId, integrationId,
                "mid.foreign", "CUSTOMER", "Foreign", occurredAt, null))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void databaseForeignKeyRejectsWrongIntegrationForAnOwnedConversation() {
        conversations.insertProviderConversation(conversationId, sellerId, integrationId, "17841400000123456", occurredAt);

        assertThatThrownBy(() -> messages.insertIfAbsent(sellerId, conversationId, otherIntegrationId,
                "mid.foreign.integration", "CUSTOMER", "Foreign", occurredAt, null))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void deletingInstagramConversationCascadesDurableHistory() {
        conversations.insertProviderConversation(conversationId, sellerId, integrationId, "17841400000123456", occurredAt);
        messages.insertIfAbsent(sellerId, conversationId, integrationId, "mid.deleted", "CUSTOMER", "Message", occurredAt, null);

        jdbc.update("DELETE FROM conversations WHERE id=? AND seller_id=?", conversationId, sellerId);

        assertThat(messages.history(sellerId, conversationId, Long.MAX_VALUE, PageRequest.of(0, 20))).isEmpty();
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void concurrentProviderMutationsWaitForTheLockAndReadTheCommittedSnapshot() throws Exception {
        var transaction = new TransactionTemplate(transactionManager);
        transaction.executeWithoutResult(tx -> conversations.insertProviderConversation(conversationId,
                sellerId, integrationId, "17841400000123456", occurredAt));
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var attemptingSecondLock = new CountDownLatch(1);
        var acquiredSecondLock = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var first = workers.submit(() -> transaction.executeWithoutResult(tx -> {
                var conversation = conversations.lockBySellerIdAndId(sellerId, conversationId).orElseThrow();
                locked.countDown();
                try {
                    if (!release.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Test lock release timed out");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
                conversation.setLastMessage("Committed by the first worker");
                conversations.saveAndFlush(conversation);
            }));
            assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
            var second = workers.submit(() -> transaction.execute(tx -> {
                assertThat(conversations.findOwnedChannel(sellerId, conversationId)).contains("INSTAGRAM");
                attemptingSecondLock.countDown();
                var conversation = conversations.lockBySellerIdAndId(sellerId, conversationId).orElseThrow();
                acquiredSecondLock.countDown();
                return conversation.getLastMessage();
            }));
            try {
                assertThat(attemptingSecondLock.await(10, TimeUnit.SECONDS)).isTrue();
                assertThat(acquiredSecondLock.await(100, TimeUnit.MILLISECONDS)).isFalse();
            } finally {
                release.countDown();
            }
            first.get(10, TimeUnit.SECONDS);
            assertThat(second.get(10, TimeUnit.SECONDS)).isEqualTo("Committed by the first worker");
        } finally {
            release.countDown();
            jdbc.update("DELETE FROM conversations WHERE seller_id=?", sellerId);
            jdbc.update("DELETE FROM seller_integrations WHERE seller_id IN (?,?)", sellerId, otherSellerId);
            jdbc.update("DELETE FROM sellers WHERE id IN (?,?)", sellerId, otherSellerId);
        }
    }

    private void seedSeller(UUID id) {
        jdbc.update("INSERT INTO sellers(id,name,email,password,created_at,updated_at) VALUES (?,'Instagram test seller',?,'hash',NOW(),NOW())",
                id, id + "@example.test");
    }

    private void seedIntegration(UUID id, UUID owner) {
        jdbc.update("INSERT INTO seller_integrations(id,seller_id,provider,provider_account_id,status) VALUES (?,?,'INSTAGRAM',?,'CONNECTED')",
                id, owner, id.toString());
    }
}
