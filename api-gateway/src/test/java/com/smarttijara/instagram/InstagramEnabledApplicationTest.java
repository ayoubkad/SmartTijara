package com.smarttijara.instagram;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.conversation.ConversationService;
import com.smarttijara.testsupport.PgVectorPostgresContainer;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.util.AopTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Real application startup and PostgreSQL migrations; Meta responses are explicitly synthetic. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "smarttijara.instagram.enabled=true", "smarttijara.instagram.client-id=123456789",
        "smarttijara.instagram.client-secret=synthetic-login-secret", "smarttijara.instagram.webhook-app-secret=synthetic-webhook-secret",
        "smarttijara.instagram.webhook-verify-token=synthetic-verify-token",
        "smarttijara.instagram.encryption-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
        "smarttijara.instagram.redirect-uri=http://localhost:8080/api/integrations/instagram/callback",
        "smarttijara.instagram.api-version=v26.0", "spring.jpa.hibernate.ddl-auto=validate",
        "smarttijara.instagram.inbox-delay-ms=3600000"
})
@Testcontainers
@ActiveProfiles("test")
class InstagramEnabledApplicationTest {
    @Container static final PostgreSQLContainer<?> postgres = PgVectorPostgresContainer.create();
    @Container static final GenericContainer<?> redisContainer = new GenericContainer<>(DockerImageName.parse("redis:7.2.5-alpine3.20")).withExposedPorts(6379);
    @DynamicPropertySource static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.data.redis.host", redisContainer::getHost);
        registry.add("spring.data.redis.port", () -> redisContainer.getMappedPort(6379));
    }
    @Autowired StringRedisTemplate redis;
    @MockBean InstagramApiClient api;
    // Explicit imports and background profile enrichment stay deterministic; disconnect avatar cleanup still runs against PostgreSQL.
    @MockBean InstagramInitialImportListener initialImport;
    @SpyBean InstagramCustomerProfileService customerProfileService;
    @Autowired InstagramProperties properties;
    @Autowired InstagramWebhookInbox inbox;
    @Autowired SellerIntegrationStore store;
    @Autowired IntegrationTokenCipher cipher;
    @Autowired InstagramIntegrationService integrations;
    @Autowired InstagramMediaService media;
    @Autowired ConversationService conversations;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper mapper;
    @Autowired PlatformTransactionManager txManager;

    @BeforeEach void suppressBackgroundProfileEnrichment() {
        doNothing().when(customerProfileService).enrichCustomerProfileAsync(any(), any(), any());
    }

    @Test void enabledBootPreservesTenantIsolationReplayAndHistoryAfterDisconnect() throws Exception {
        assertThat(properties.isEnabled()).isTrue();
        UUID sellerA = seller(), sellerB = seller();
        String account = "178414000000001";
        var integration = new TransactionTemplate(txManager).execute(tx -> store.save(sellerA, -1,
                new InstagramApiClient.Profile(account, "synthetic_merchant", "BUSINESS"),
                cipher.encrypt("synthetic-token", sellerA + ":INSTAGRAM:" + account), Instant.now().plusSeconds(86400), InstagramApiClient.SCOPES));
        String body = """
                {"object":"instagram","entry":[{"id":"%s","messaging":[{"sender":{"id":"987654321012345"},
                "recipient":{"id":"%s"},"timestamp":%d,"message":{"mid":"synthetic-inbound-mid","text":"Bonjour"}}]}]}
                """.formatted(account, account, Instant.now().toEpochMilli());
        inbox.accept(mapper.readTree(body)); inbox.accept(mapper.readTree(body));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM provider_webhook_inbox", Long.class)).isEqualTo(1);
        AopTestUtils.<InstagramWebhookInbox>getUltimateTargetObject(inbox).drain();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM conversation_messages", Long.class)).isEqualTo(1);
        assertThat(conversations.list(sellerA, "ALL", 0, 20).getTotalElements()).isEqualTo(1);
        assertThat(conversations.list(sellerB, "ALL", 0, 20).getTotalElements()).isZero();
        assertThat(redis.opsForStream().size(com.smarttijara.conversation.ConversationStreamConstants.STREAM_KEY_PREFIX + sellerA)).isEqualTo(2);
        var conversation = conversations.list(sellerA, "ALL", 0, 20).getContent().get(0);
        assertThat(conversation.channel()).isEqualTo("INSTAGRAM");
        assertThat(conversation.customerPhone()).isNull();
        assertThatThrownBy(() -> conversations.detail(sellerB, conversation.id(), null, 20)).isInstanceOf(IllegalArgumentException.class);
        inbox.accept(mapper.readTree(body));
        AopTestUtils.<InstagramWebhookInbox>getUltimateTargetObject(inbox).drain();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM conversation_messages", Long.class)).isEqualTo(1);
        assertThat(integrations.disconnect(sellerA).status()).isEqualTo("DISCONNECTED");
        assertThat(store.seller(sellerA).orElseThrow().ciphertext()).isNull();
        assertThat(conversations.detail(sellerA, conversation.id(), null, 20).messages()).hasSize(1);
        assertThatThrownBy(() -> integrations.sendText(sellerA, integration.id(), "987654321012345", "Hello", Instant.now()))
                .hasMessageContaining("INSTAGRAM_RECONNECT_REQUIRED");
        verifyNoInteractions(api);
    }
    private UUID seller() {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO sellers(id,name,email,password,plan,created_at,updated_at) VALUES(?,?,?,'synthetic','FREE',NOW(),NOW())",
                id, "Synthetic merchant", id + "@test.local");
        return id;
    }

    @Test void merchantDisconnectWinsTokenRenewalAndAccountOwnershipIsRetained() {
        UUID sellerA = seller(), sellerB = seller();
        String account = "178414000000002";
        var profile = new InstagramApiClient.Profile(account, "synthetic_creator", "MEDIA_CREATOR");
        var original = new TransactionTemplate(txManager).execute(tx -> store.save(sellerA, -1, profile,
                cipher.encrypt("synthetic-token", sellerA + ":INSTAGRAM:" + account), Instant.now().plusSeconds(86400), InstagramApiClient.SCOPES));
        assertThat(store.renew(original, cipher.encrypt("renewed-token", original.encryptionContext()), Instant.now().plusSeconds(172800))).isTrue();
        integrations.disconnect(sellerA);
        assertThat(store.renew(original, cipher.encrypt("stale-renewal-token", original.encryptionContext()), Instant.now().plusSeconds(172800))).isFalse();
        var disconnected = store.seller(sellerA).orElseThrow();
        assertThat(disconnected.status()).isEqualTo("DISCONNECTED");
        assertThat(disconnected.ciphertext()).isNull();
        assertThat(disconnected.generation()).isGreaterThan(original.generation());
        assertThatThrownBy(() -> new TransactionTemplate(txManager).execute(tx -> store.save(sellerB, -1, profile,
                "irrelevant", Instant.now().plusSeconds(86400), List.of())))
                .isInstanceOf(InstagramApiClient.ConnectionFailure.class);
        assertThat(store.seller(sellerB)).isEmpty();
    }

    @Test void oauthReconnectPreservesOwnedMediaAndConversationHistoryWithoutDuplicates() throws Exception {
        UUID sellerA = seller(), sellerB = seller();
        String account = "178414000000003", sender = "987654321012346";
        var profile = new InstagramApiClient.Profile(account, "synthetic_lifecycle_merchant", "BUSINESS");
        when(api.exchangeCode("synthetic-connect-code")).thenReturn(
                new InstagramApiClient.Token("synthetic-first-token", 86400, InstagramApiClient.SCOPES));
        when(api.exchangeCode("synthetic-reconnect-code")).thenReturn(
                new InstagramApiClient.Token("synthetic-second-token", 86400, InstagramApiClient.SCOPES));
        when(api.profile("synthetic-first-token")).thenReturn(profile);
        when(api.profile("synthetic-second-token")).thenReturn(profile);
        var providerMedia = mapper.readTree("""
                {"data":[
                  {"id":"1003001","media_type":"IMAGE","media_url":"https://cdn.example/image.jpg",
                   "permalink":"https://www.instagram.com/p/synthetic/","timestamp":"2026-09-23T22:27:59+0000"},
                  {"id":"1003002","media_type":"VIDEO","media_product_type":"REELS",
                   "media_url":"https://cdn.example/reel.mp4","timestamp":"2026-09-23T22:53:19+0000"}
                ]}
                """);
        when(api.media(eq(account), anyString(), eq(false), isNull())).thenReturn(providerMedia);
        try {
            var original = integrations.connect(new InstagramOAuthStateStore.Binding(sellerA, -1), "synthetic-connect-code");
            assertThat(original.status()).isEqualTo("CONNECTED");
            assertThat(original.sellerId()).isEqualTo(sellerA);
            assertThat(original.accountId()).isEqualTo(account);
            assertThat(original.ciphertext()).startsWith("v1.").doesNotContain("synthetic-first-token");
            assertThat(cipher.decrypt(original.ciphertext(), original.encryptionContext())).isEqualTo("synthetic-first-token");
            assertThat(integrations.view(sellerA).integrationId()).isEqualTo(original.id());
            assertThat(media.importMedia(sellerA, false, null).status()).isEqualTo("COMPLETE");
            var originalMediaIds = jdbc.queryForList(
                    "SELECT id FROM integration_media WHERE seller_id=? AND integration_id=? ORDER BY external_media_id",
                    Long.class, sellerA, original.id());
            assertThat(originalMediaIds).hasSize(2);
            assertThat(media.importMedia(sellerA, false, null).imported()).isEqualTo(2);
            assertThat(jdbc.queryForList(
                    "SELECT id FROM integration_media WHERE seller_id=? AND integration_id=? ORDER BY external_media_id",
                    Long.class, sellerA, original.id())).isEqualTo(originalMediaIds);
            assertThat(media.list(sellerB, false, null).items()).isEmpty();
            for (var row : jdbc.queryForList(
                    "SELECT seller_id,integration_id,external_media_id,metadata FROM integration_media WHERE integration_id=? ORDER BY external_media_id",
                    original.id())) {
                assertThat(row.get("seller_id")).isEqualTo(sellerA);
                assertThat(row.get("integration_id")).isEqualTo(original.id());
                var metadata = mapper.readTree(row.get("metadata").toString());
                assertThat(metadata.path("id").asText()).isEqualTo(row.get("external_media_id"));
                assertThat(metadata.path("mediaUrl").asText()).startsWith("https://");
                assertThat(Instant.parse(metadata.path("timestamp").asText())).isEqualTo(
                        "1003001".equals(row.get("external_media_id"))
                                ? Instant.parse("2026-09-23T22:27:59Z") : Instant.parse("2026-09-23T22:53:19Z"));
            }
            var occurredAt = Instant.now();
            var conversation = conversations.recordProviderMessage(sellerA, original.id(), "INSTAGRAM", sender,
                    "synthetic-lifecycle-mid", "Historical customer message", "CUSTOMER", occurredAt);
            var originalMessageIds = jdbc.queryForList(
                    "SELECT id FROM conversation_messages WHERE seller_id=? AND integration_id=? ORDER BY id",
                    Long.class, sellerA, original.id());
            assertThat(originalMessageIds).hasSize(1);
            conversations.takeover(sellerA, conversation.id());
            assertThat(integrations.disconnect(sellerA).status()).isEqualTo("DISCONNECTED");
            var disconnected = store.seller(sellerA).orElseThrow();
            assertThat(disconnected.ciphertext()).isNull();
            assertThat(disconnected.id()).isEqualTo(original.id());
            assertThat(media.list(sellerA, false, null).items()).hasSize(2);
            assertThat(conversations.detail(sellerA, conversation.id(), null, 20).messages()).hasSize(1);
            clearInvocations(api);
            assertThatThrownBy(() -> media.importMedia(sellerA, false, null)).hasMessageContaining("INSTAGRAM_RECONNECT_REQUIRED");
            assertThatThrownBy(() -> conversations.sendMessage(sellerA, conversation.id(), "Blocked reply", null))
                    .hasMessageContaining("INSTAGRAM_RECONNECT_REQUIRED");
            verifyNoInteractions(api);

            var reconnected = integrations.connect(new InstagramOAuthStateStore.Binding(sellerA, disconnected.revision()),
                    "synthetic-reconnect-code");
            assertThat(reconnected.id()).isEqualTo(original.id());
            assertThat(reconnected.sellerId()).isEqualTo(sellerA);
            assertThat(reconnected.accountId()).isEqualTo(account);
            assertThat(reconnected.generation()).isGreaterThan(disconnected.generation());
            assertThat(cipher.decrypt(reconnected.ciphertext(), reconnected.encryptionContext())).isEqualTo("synthetic-second-token");
            assertThat(media.importMedia(sellerA, false, null).status()).isEqualTo("COMPLETE");
            assertThat(jdbc.queryForList(
                    "SELECT id FROM integration_media WHERE seller_id=? AND integration_id=? ORDER BY external_media_id",
                    Long.class, sellerA, reconnected.id())).isEqualTo(originalMediaIds);
            var replay = conversations.recordProviderMessage(sellerA, reconnected.id(), "INSTAGRAM", sender,
                    "synthetic-lifecycle-mid", "Replayed changed content", "CUSTOMER", occurredAt);
            assertThat(replay.id()).isEqualTo(conversation.id());
            assertThat(jdbc.queryForList(
                    "SELECT id FROM conversation_messages WHERE seller_id=? AND integration_id=? ORDER BY id",
                    Long.class, sellerA, reconnected.id())).isEqualTo(originalMessageIds);
            assertThat(conversations.detail(sellerA, conversation.id(), null, 20).messages())
                    .singleElement().extracting(com.smarttijara.conversation.ConversationDTOs.ChatMessage::content)
                    .isEqualTo("Historical customer message");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM seller_integrations WHERE seller_id=?", Long.class, sellerA)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM conversations WHERE seller_id=?", Long.class, sellerA)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM products WHERE seller_id=?", Long.class, sellerA)).isZero();
            assertThatThrownBy(() -> integrations.connect(new InstagramOAuthStateStore.Binding(sellerB, -1), "synthetic-reconnect-code"))
                    .isInstanceOfSatisfying(InstagramApiClient.ConnectionFailure.class,
                            failure -> assertThat(failure.outcome()).isEqualTo("account_in_use"));
            assertThat(store.seller(sellerB)).isEmpty();
            assertThat(conversations.list(sellerB, "ALL", 0, 20).getTotalElements()).isZero();
            assertThatThrownBy(() -> conversations.detail(sellerB, conversation.id(), null, 20)).isInstanceOf(IllegalArgumentException.class);
        } finally {
            jdbc.update("DELETE FROM conversations WHERE seller_id IN (?,?)", sellerA, sellerB);
            jdbc.update("DELETE FROM seller_integrations WHERE seller_id IN (?,?)", sellerA, sellerB);
            jdbc.update("DELETE FROM sellers WHERE id IN (?,?)", sellerA, sellerB);
        }
    }
}
