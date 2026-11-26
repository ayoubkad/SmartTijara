package com.smarttijara.instagram;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.smarttijara.conversation.ConversationService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

/** Synthetic ingress fixtures. Durable source epochs and lock serialization are covered by PostgreSQL tests. */
class InstagramUnifiedWebhookTest {
    private static final Instant NOW = Instant.parse("2026-11-04T10:00:00Z");
    private static final String ACCOUNT = "178414000000031", SENDER = "987654321000031";
    private final ObjectMapper mapper = new ObjectMapper();
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final SellerIntegrationStore store = mock(SellerIntegrationStore.class);
    private final ConversationService conversations = mock(ConversationService.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final SellerIntegrationStore.Integration integration = mock(SellerIntegrationStore.Integration.class);
    private final InstagramProperties properties = new InstagramProperties();
    private InstagramWebhookInbox inbox;

    @BeforeEach void setup() {
        properties.setEnabled(true); properties.setUnifiedEnabled(true);
        when(integration.id()).thenReturn(UUID.randomUUID());
        when(integration.sellerId()).thenReturn(UUID.randomUUID());
        when(integration.accountId()).thenReturn(ACCOUNT);
        when(integration.status()).thenReturn("CONNECTED");
        when(integration.expiresAt()).thenReturn(NOW.plusSeconds(3600));
        when(integration.generation()).thenReturn(7L);
        when(store.account(ACCOUNT)).thenReturn(Optional.of(integration));
        when(store.lockIngress(integration)).thenReturn(integration);
        when(store.admitSource(eq(integration), any(), any())).thenReturn(true);
        when(transactions.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus());
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);
        inbox = new InstagramWebhookInbox(jdbc, store, conversations, transactions,
                new SimpleMeterRegistry(), Clock.fixed(NOW, ZoneOffset.UTC), properties);
    }

    @Test void unifiedTextUsesExistingNormalizedInboxIdentityAndPreservesProviderId() {
        inbox.accept(envelope(event("new.mid.provider-original")), InstagramConnectionMode.UNIFIED_LOGIN);
        ArgumentCaptor<Object[]> values = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).update(contains("INSERT INTO provider_webhook_inbox"), values.capture());
        assertThat(values.getValue()).containsExactly(integration.id(), 7L, "new.mid.provider-original", SENDER,
                "synthetic customer text", java.sql.Timestamp.from(NOW), "SUPPORTED_TEXT", "TEXT", 0, null,"UNIFIED_LOGIN");
        verify(store).observeUnifiedWebhook(integration, NOW);
        verify(store).admitSource(integration, InstagramConnectionMode.UNIFIED_LOGIN, NOW);
        verifyNoInteractions(conversations);
    }

    @Test void pendingUnifiedWebhookProvesCandidateWithoutQueuingACompetingAiSource() {
        when(store.admitSource(integration, InstagramConnectionMode.UNIFIED_LOGIN, NOW)).thenReturn(false);
        inbox.accept(envelope(event("different.mid.same-business-event")), InstagramConnectionMode.UNIFIED_LOGIN);
        verify(store).observeUnifiedWebhook(integration, NOW);
        verifyNoInteractions(jdbc, conversations);
    }

    @Test void unifiedImageUsesTheExistingMediaNormalization() {
        ObjectNode event = event("unified.image.mid");
        ObjectNode message = (ObjectNode) event.path("message"); message.remove("text");
        message.putArray("attachments").addObject().put("type", "image").putObject("payload")
                .put("url", "https://media.example.invalid/synthetic-image.jpg");
        inbox.accept(envelope(event), InstagramConnectionMode.UNIFIED_LOGIN);
        ArgumentCaptor<Object[]> values = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).update(contains("INSERT INTO provider_webhook_inbox"), values.capture());
        assertThat(values.getValue()[6]).isEqualTo("SUPPORTED_MEDIA");
        assertThat(values.getValue()[7]).isEqualTo("IMAGE");
        assertThat(values.getValue()[8]).isEqualTo(1);
    }

    @Test void replyKeepsTheExistingTextSourceContract() {
        ObjectNode event = event("unified.reply.mid");
        ((ObjectNode) event.path("message")).putObject("reply_to").putObject("story")
                .put("id", "179000000000001").put("url", "https://media.example.invalid/synthetic-story.jpg");
        inbox.accept(envelope(event), InstagramConnectionMode.UNIFIED_LOGIN);
        ArgumentCaptor<Object[]> values = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).update(contains("INSERT INTO provider_webhook_inbox"), values.capture());
        assertThat(values.getValue()[4]).isEqualTo("synthetic customer text");
        assertThat(values.getValue()[6]).isEqualTo("SUPPORTED_TEXT");
        assertThat(values.getValue()[7]).isEqualTo("STORY_REPLY");
    }

    @Test void disconnectedLegacyConnectionDoesNotPreventPendingUnifiedWebhookProof() {
        when(integration.status()).thenReturn("DISCONNECTED");
        inbox.accept(envelope(event("safe.pending.probe")), InstagramConnectionMode.UNIFIED_LOGIN);
        verify(store).observeUnifiedWebhook(integration, NOW);
        verifyNoInteractions(jdbc, conversations);
    }

    @Test void unifiedNonExpiringCredentialRemainsEligibleWithoutInventingASixtyDayExpiry() {
        when(integration.expiresAt()).thenReturn(null);
        when(integration.nonExpiring()).thenReturn(true);
        inbox.accept(envelope(event("nonexpiring.token.message")), InstagramConnectionMode.UNIFIED_LOGIN);
        verify(jdbc).update(contains("INSERT INTO provider_webhook_inbox"), any(Object[].class));
    }

    @Test void expiredUnifiedCredentialCannotQueueBusinessMessage() {
        when(integration.expiresAt()).thenReturn(NOW.minusSeconds(1));
        inbox.accept(envelope(event("expired.token.message")), InstagramConnectionMode.UNIFIED_LOGIN);
        verifyNoInteractions(jdbc, conversations);
    }

    @Test void inactiveLegacyDeliveryIsAcknowledgedWithoutAnotherCustomerMessage() {
        when(store.admitSource(integration, InstagramConnectionMode.INSTAGRAM_LOGIN, NOW)).thenReturn(false);
        inbox.accept(envelope(event("old.mid.same-business-event")));
        verifyNoInteractions(jdbc, conversations);
        verify(store, never()).observeUnifiedWebhook(any(), any());
    }

    @Test void concurrentDualDeliveryWithDifferentIdsOnlyAdmitsTheSelectedSource() throws Exception {
        when(store.admitSource(eq(integration), any(), any())).thenAnswer(invocation ->
                invocation.getArgument(1) == InstagramConnectionMode.INSTAGRAM_LOGIN);
        CountDownLatch start = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var legacy = workers.submit(() -> { await(start); inbox.accept(envelope(event("legacy.mid"))); });
            var unified = workers.submit(() -> { await(start); inbox.accept(envelope(event("unified.mid")), InstagramConnectionMode.UNIFIED_LOGIN); });
            start.countDown(); legacy.get(10, TimeUnit.SECONDS); unified.get(10, TimeUnit.SECONDS);
        }
        ArgumentCaptor<Object[]> values = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).update(contains("INSERT INTO provider_webhook_inbox"), values.capture());
        assertThat(values.getValue()[2]).isEqualTo("legacy.mid");
        verifyNoInteractions(conversations);
    }

    @Test void unknownChangesShapeIsNeverGuessedIntoACustomerMessage() {
        ObjectNode root = envelope(null);
        ((ObjectNode) root.path("entry").get(0)).putArray("changes").addObject().put("field", "messages")
                .set("value", event("unverified.changes.shape"));
        inbox.accept(root, InstagramConnectionMode.UNIFIED_LOGIN);
        verifyNoInteractions(jdbc, conversations);
        verify(store, never()).observeUnifiedWebhook(any(), any());
    }

    @Test void echoAndReactionCannotVerifyACandidateOrQueueAi() {
        ObjectNode echo = event("echo.mid"); ((ObjectNode) echo.path("message")).put("is_echo", true);
        ObjectNode reaction = event("reaction.mid"); reaction.remove("message");
        reaction.putObject("reaction").put("mid", "original.target.mid").put("action", "react");
        inbox.accept(envelope(echo), InstagramConnectionMode.UNIFIED_LOGIN);
        inbox.accept(envelope(reaction), InstagramConnectionMode.UNIFIED_LOGIN);
        verifyNoInteractions(jdbc, conversations);
        verify(store, never()).observeUnifiedWebhook(any(), any());
    }

    @Test void invalidAddressingCannotVerifyAnAuthorizedCandidate() {
        ObjectNode event = event("foreign.recipient.mid"); ((ObjectNode) event.path("recipient")).put("id", "111111");
        inbox.accept(envelope(event), InstagramConnectionMode.UNIFIED_LOGIN);
        verifyNoInteractions(jdbc, conversations);
        verify(store, never()).observeUnifiedWebhook(any(), any());
    }

    private ObjectNode event(String mid) {
        ObjectNode event = mapper.createObjectNode().put("timestamp", NOW.toEpochMilli());
        event.putObject("sender").put("id", SENDER); event.putObject("recipient").put("id", ACCOUNT);
        event.putObject("message").put("mid", mid).put("text", "synthetic customer text");
        return event;
    }
    private ObjectNode envelope(ObjectNode event) {
        ObjectNode root = mapper.createObjectNode().put("object", "instagram");
        ObjectNode entry = root.putArray("entry").addObject().put("id", ACCOUNT);
        if (event != null) entry.putArray("messaging").add(event);
        return root;
    }
    private static void await(CountDownLatch latch) {
        try { if (!latch.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Start barrier timed out"); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
    }
}
