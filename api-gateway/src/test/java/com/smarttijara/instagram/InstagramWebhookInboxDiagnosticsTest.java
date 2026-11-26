package com.smarttijara.instagram;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.smarttijara.conversation.ConversationService;
import com.smarttijara.conversation.ConversationMediaRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

class InstagramWebhookInboxDiagnosticsTest {
    private static final Instant NOW = Instant.parse("2026-10-04T18:00:00Z");
    private static final String ACCOUNT = "178414000000031";
    private static final String SENDER = "987654321000031";
    private static final String MID = "private-provider-message-id";
    private static final String CONTENT = "private-message-content-never-log";
    private final UUID seller = UUID.randomUUID();
    private final UUID integrationId = UUID.randomUUID();
    private final UUID requestId = UUID.randomUUID();
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final SellerIntegrationStore store = mock(SellerIntegrationStore.class);
    private final ConversationService conversations = mock(ConversationService.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final ObjectMapper mapper = new ObjectMapper();
    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
    private final Logger logger = (Logger) LoggerFactory.getLogger(InstagramWebhookTrace.class);
    private final ListAppender<ILoggingEvent> captured = new ListAppender<>();
    private InstagramWebhookTrace.Scope scope;
    private InstagramWebhookInbox inbox;
    private boolean committed;

    @BeforeEach void setup() {
        when(store.account(ACCOUNT)).thenReturn(Optional.of(integration("CONNECTED", NOW.plusSeconds(86400), seller)));
        when(store.lockIngress(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(store.admitSource(any(), any(), any())).thenReturn(true);
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);
        when(transactions.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        doAnswer(invocation -> {
            assertThat(logs()).noneMatch(value -> value.contains("INSTAGRAM_INBOX_PERSISTENCE"));
            committed = true; return null;
        }).when(transactions).commit(any());
        inbox = new InstagramWebhookInbox(jdbc, store, conversations, transactions, metrics,
                Clock.fixed(NOW, ZoneOffset.UTC), new InstagramProperties());
        captured.start(); logger.addAppender(captured);
        scope = InstagramWebhookTrace.start(requestId);
    }
    @AfterEach void cleanup() {
        try {
            for (String log : logs()) assertThat(log).doesNotContain(ACCOUNT, SENDER, MID, CONTENT, "private-user",
                    "private-encrypted-token", "private-db-error", seller.toString(), integrationId.toString());
        } finally {
            scope.close(); logger.detachAppender(captured); captured.stop(); metrics.close();
        }
    }

    @Test void unknownAccountIsClassifiedBeforeLookupAndNeverQueued() {
        when(store.account(ACCOUNT)).thenReturn(Optional.empty());
        inbox.accept(envelope(event()));
        var logs = logs();
        assertThat(logs.get(0)).contains("INSTAGRAM_WEBHOOK_EVENT_CLASSIFIED", "event_type=MESSAGE_EVENT");
        assertThat(logs.get(1)).contains("INSTAGRAM_ACCOUNT_RESOLUTION", "result=NOT_FOUND", "reason=UNKNOWN_ACCOUNT");
        assertThat(logs.get(2)).contains("INSTAGRAM_WEBHOOK_EVENT_SKIPPED", "reason=UNKNOWN_ACCOUNT");
        assertThat(logs).noneMatch(value -> value.contains("INSTAGRAM_SELLER_RESOLUTION") || value.contains("INSTAGRAM_INBOX_PERSISTENCE"));
        verifyNoInteractions(jdbc, conversations);
    }
    @ParameterizedTest
    @ValueSource(strings = {"messages", "comments"})
    void changesStructureIsClassifiedButExistingMessagingOnlyFilterIsPreserved(String field) {
        ObjectNode root = envelope(null);
        ((ObjectNode) root.path("entry").get(0)).putArray("changes").addObject().put("field", field).putObject("value").put("private", CONTENT);
        inbox.accept(root);
        assertThat(logs().get(0)).contains("event_type=" + (field.equals("messages") ? "CHANGES_MESSAGES_EVENT" : "CHANGES_OTHER_EVENT"));
        assertThat(logs()).anyMatch(value -> value.contains("INSTAGRAM_ACCOUNT_RESOLUTION") && value.contains("result=FOUND"));
        assertThat(logs()).anyMatch(value -> value.contains("INSTAGRAM_SELLER_RESOLUTION") && value.contains("result=FOUND"));
        assertThat(logs()).anyMatch(value -> value.contains("reason=NO_MESSAGING_EVENTS"));
        verifyNoInteractions(jdbc, conversations);
    }
    @Test void emptyEnvelopeIsExplicitAndDoesNotResolveAnAccount() {
        ObjectNode root = mapper.createObjectNode().put("object", "instagram"); root.putArray("entry");
        inbox.accept(root);
        assertThat(logs()).hasSize(1).allMatch(value -> value.contains("event_type=EMPTY_ENVELOPE"));
        verifyNoInteractions(store, jdbc, conversations);
    }
    @ParameterizedTest
    @ValueSource(strings = {"wrong-object", "entry-not-array"})
    void invalidEnvelopeStillThrowsBeforeTransactionOrLookup(String kind) {
        ObjectNode root = envelope(event());
        if (kind.equals("wrong-object")) root.put("object", "other"); else root.putObject("entry");
        assertThatThrownBy(() -> inbox.accept(root)).isInstanceOf(IllegalArgumentException.class);
        assertThat(logs()).hasSize(1).allMatch(value -> value.contains("event_type=INVALID") && value.contains("reason=INVALID_ENVELOPE"));
        verifyNoInteractions(transactions, store, jdbc, conversations);
    }
    @Test void noEventsAreExplicitWithoutChangingAcknowledgementSemantics() {
        inbox.accept(envelope(null));
        assertThat(logs().get(0)).contains("event_type=NO_EVENTS");
        assertThat(logs()).anyMatch(value -> value.contains("reason=NO_MESSAGING_EVENTS"));
        assertThat(committed).isTrue();
        assertThat(metrics.counter("instagram.webhook.received").count()).isEqualTo(1);
        verifyNoInteractions(jdbc, conversations);
    }
    @ParameterizedTest
    @ValueSource(strings = {"DISCONNECTED", "EXPIRED", "NO_EXPIRY"})
    void ineligibleIntegrationIsFoundButCannotQueue(String kind) {
        when(store.account(ACCOUNT)).thenReturn(Optional.of(integration(kind.equals("DISCONNECTED") ? "DISCONNECTED" : "CONNECTED",
                kind.equals("NO_EXPIRY") ? null : kind.equals("EXPIRED") ? NOW : NOW.plusSeconds(86400), seller)));
        inbox.accept(envelope(event()));
        assertThat(logs()).anyMatch(value -> value.contains("INSTAGRAM_ACCOUNT_RESOLUTION") && value.contains("result=FOUND"));
        assertThat(logs()).anyMatch(value -> value.contains("reason=" + (kind.equals("DISCONNECTED") ? "DISCONNECTED_INTEGRATION" : "EXPIRED_TOKEN")));
        assertThat(logs()).noneMatch(value -> value.contains("INSTAGRAM_SELLER_RESOLUTION") || value.contains("INSTAGRAM_INBOX_PERSISTENCE"));
        verifyNoInteractions(jdbc, conversations);
    }
    @ParameterizedTest
    @ValueSource(strings = {"NO_MESSAGE", "ECHO", "DELETED", "INVALID_ADDRESSING", "INVALID_MESSAGE_ID", "EMPTY_CONTENT", "INVALID_TIMESTAMP"})
    void existingEventFiltersHaveFixedSkipReasonsAndNoQueueWrites(String reason) {
        ObjectNode event = event(); ObjectNode message = (ObjectNode) event.path("message");
        switch (reason) {
            case "NO_MESSAGE" -> event.remove("message");
            case "ECHO" -> message.put("is_echo", true);
            case "DELETED" -> message.put("is_deleted", true);
            case "INVALID_ADDRESSING" -> ((ObjectNode) event.path("recipient")).put("id", SENDER);
            case "INVALID_MESSAGE_ID" -> message.remove("mid");
            case "EMPTY_CONTENT" -> message.put("text", " ");
            case "INVALID_TIMESTAMP" -> event.put("timestamp", NOW.plusSeconds(61).toEpochMilli());
            default -> throw new AssertionError();
        }
        inbox.accept(envelope(event));
        assertThat(logs()).anyMatch(value -> value.contains("INSTAGRAM_WEBHOOK_EVENT_SKIPPED") && value.contains("reason=" + reason));
        if (reason.equals("ECHO")) assertThat(logs().get(0)).contains("event_type=ECHO_MESSAGE_EVENT");
        if (reason.equals("DELETED")) assertThat(logs().get(0)).contains("event_type=DELETED_MESSAGE_EVENT");
        if (reason.equals("NO_MESSAGE")) assertThat(logs().get(0)).contains("event_type=NON_MESSAGE_MESSAGING_EVENT");
        verifyNoInteractions(jdbc, conversations);
    }
    @Test void explicitSelfMarkerCannotQueueAnAiSource() {
        ObjectNode event = event();
        ((ObjectNode) event.path("message")).put("is_self", true);
        inbox.accept(envelope(event));
        assertThat(logs().get(0)).contains("event_type=SELF_MESSAGE_EVENT");
        assertThat(logs()).anyMatch(value -> value.contains("reason=SELF"));
        verifyNoInteractions(jdbc, conversations);
    }
    @Test void senderMatchingAccountDoesNotInventSelfClassification() {
        ObjectNode event = event();
        ((ObjectNode) event.path("sender")).put("id", ACCOUNT);
        inbox.accept(envelope(event));
        assertThat(logs().get(0)).contains("event_type=MESSAGE_EVENT");
        assertThat(logs()).anyMatch(value -> value.contains("reason=INVALID_ADDRESSING"));
        verifyNoInteractions(jdbc, conversations);
    }
    @Test void committedInsertKeepsExtractionAndLogsSavedOnlyAfterCommit() {
        inbox.accept(envelope(event()));
        verify(jdbc).update(argThat(sql -> sql.contains("ON CONFLICT(integration_id,provider_message_id) DO NOTHING")),
                eq(integrationId), eq(9L), eq(MID), eq(SENDER), eq(CONTENT), eq(Timestamp.from(NOW)), eq("SUPPORTED_TEXT"), eq("TEXT"), eq(0), isNull(), eq("INSTAGRAM_LOGIN"));
        assertThat(committed).isTrue();
        assertThat(logs().get(logs().size() - 1)).contains("INSTAGRAM_INBOX_PERSISTENCE", "result=SAVED", "request_id=" + requestId);
        assertThat(metrics.counter("instagram.webhook.received").count()).isEqualTo(1);
        verifyNoInteractions(conversations);
    }
    @Test void duplicateQueueInsertIsReportedOnlyAfterSuccessfulTransaction() {
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(0);
        inbox.accept(envelope(event()));
        assertThat(committed).isTrue();
        assertThat(logs()).anyMatch(value -> value.contains("INSTAGRAM_INBOX_PERSISTENCE") && value.contains("result=DUPLICATE"));
        assertThat(logs()).noneMatch(value -> value.contains("result=SAVED"));
        verifyNoInteractions(conversations);
    }
    @Test void rollbackNeverClaimsEarlierInsertSavedAndPreservesOriginalException() {
        var failure = new IllegalStateException("private-db-error " + CONTENT);
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1).thenThrow(failure);
        ObjectNode root = envelope(event());
        ((com.fasterxml.jackson.databind.node.ArrayNode) root.path("entry").get(0).path("messaging")).add(event());
        assertThatThrownBy(() -> inbox.accept(root)).isSameAs(failure);
        verify(transactions).rollback(any()); verify(transactions, never()).commit(any());
        assertThat(logs()).anyMatch(value -> value.contains("INSTAGRAM_INBOX_PERSISTENCE") && value.contains("result=FAILED") && value.contains("reason=PERSISTENCE_ERROR"));
        assertThat(logs()).noneMatch(value -> value.contains("result=SAVED") || value.contains("result=DUPLICATE"));
        assertThat(metrics.counter("instagram.webhook.received").count()).isZero();
        verifyNoInteractions(conversations);
    }
    @Test void documentedImagePersistsItsKindWithoutThePrivatePayload() {
        ObjectNode event = event(); ObjectNode message = (ObjectNode) event.path("message");
        message.remove("text"); message.putArray("attachments").addObject().put("type", "image")
                .putObject("payload").put("url", "https://media.example.invalid/synthetic");
        inbox.accept(envelope(event));
        verify(jdbc).update(anyString(), eq(integrationId), eq(9L), eq(MID), eq(SENDER),
                eq("[Image Instagram — contenu non analysé]"), eq(Timestamp.from(NOW)), eq("SUPPORTED_MEDIA"), eq("IMAGE"), eq(1), isNull(), eq("INSTAGRAM_LOGIN"));
    }

    @Test void imageLocatorIsEncryptedBeforeTheDurableInboxInsertAndBoundToItsAttachment() throws Exception {
        String locator = "https://media.example.invalid/private-photo.jpg?signature=private-locator-secret";
        var cipher = new IntegrationTokenCipher(InstagramSecurityTest.properties());
        inbox.setMedia(new ConversationMediaRepository(jdbc, mapper, cipher));
        ObjectNode event = event(); ObjectNode message = (ObjectNode) event.path("message");
        message.remove("text");
        message.putArray("attachments").addObject().put("type", "image").putObject("payload").put("url", locator);
        inbox.accept(envelope(event));
        ArgumentCaptor<String> sealed = ArgumentCaptor.forClass(String.class);
        verify(jdbc).update(argThat(sql -> sql.contains("attachment_descriptors") && sql.contains("?::jsonb")),
                eq(integrationId), eq(9L), eq(MID), eq(SENDER), eq("[Image Instagram — contenu non analysé]"),
                eq(Timestamp.from(NOW)), eq("SUPPORTED_MEDIA"), eq("IMAGE"), eq(1), sealed.capture(), eq("INSTAGRAM_LOGIN"));
        assertThat(sealed.getValue()).doesNotContain(locator, "private-locator-secret", "private-photo.jpg");
        var descriptor = mapper.readTree(sealed.getValue()).get(0);
        UUID attachmentId = UUID.fromString(descriptor.path("id").asText());
        assertThat(descriptor.path("position").asInt()).isZero();
        assertThat(descriptor.path("locator").asText()).startsWith("v1.");
        assertThat(cipher.decrypt(descriptor.path("locator").asText(), ConversationMediaRepository.context(attachmentId)))
                .isEqualTo(locator);
        assertThatThrownBy(() -> cipher.decrypt(descriptor.path("locator").asText(),
                ConversationMediaRepository.context(UUID.randomUUID()))).isInstanceOf(IllegalStateException.class);
        assertThat(logs()).noneMatch(value -> value.contains(locator) || value.contains("private-locator-secret"));
        verifyNoInteractions(conversations);
    }

    @Test void unknownMessageAttachmentIsPersistedAsUnknownWithoutAnAttachmentLabel() {
        ObjectNode event = event(); ObjectNode message = (ObjectNode) event.path("message");
        message.remove("text"); message.putArray("attachments").addObject().put("type", "future_provider_type")
                .putObject("payload").put("url", "https://private.example.invalid/synthetic");
        inbox.accept(envelope(event));
        verify(jdbc).update(anyString(), eq(integrationId), eq(9L), eq(MID), eq(SENDER),
                eq("[Contenu Instagram non identifié — décrivez votre demande par écrit]"), eq(Timestamp.from(NOW)),
                eq("UNKNOWN_EVENT"), eq("UNKNOWN"), eq(1), isNull(), eq("INSTAGRAM_LOGIN"));
    }

    @Test void referralWithTextKeepsOnlyItsUserTextAndBoundedMetadata() {
        ObjectNode event = event(); ObjectNode message = (ObjectNode) event.path("message");
        message.putObject("referral").put("ref", "private-referral").put("source", "ADS")
                .put("type", "OPEN_THREAD").putObject("ads_context_data").put("photo_url", "https://private.example.invalid/photo");
        inbox.accept(envelope(event));
        verify(jdbc).update(anyString(), eq(integrationId), eq(9L), eq(MID), eq(SENDER),
                eq(CONTENT), eq(Timestamp.from(NOW)), eq("SUPPORTED_TEXT"), eq("REFERRAL"), eq(0), isNull(), eq("INSTAGRAM_LOGIN"));
    }

    @Test void reactionTargetMidDoesNotCreateAnotherCustomerMessage() {
        ObjectNode event = event(); event.remove("message");
        event.putObject("reaction").put("mid", MID).put("action", "react").put("reaction", "love").put("emoji", "❤");
        inbox.accept(envelope(event));
        verifyNoInteractions(jdbc, conversations);
        assertThat(logs()).anyMatch(value -> value.contains("reason=NO_MESSAGE"));
    }
    @Test void longContentTruncationIsUnchangedAndNeverLogged() {
        ObjectNode event = event(); String content = CONTENT.repeat(600);
        ((ObjectNode) event.path("message")).put("text", content);
        inbox.accept(envelope(event));
        verify(jdbc).update(anyString(), eq(integrationId), eq(9L), eq(MID), eq(SENDER), eq(content.substring(0, 16000)), eq(Timestamp.from(NOW)), eq("SUPPORTED_TEXT"), eq("TEXT"), eq(0), isNull(), eq("INSTAGRAM_LOGIN"));
    }
    @Test void sellerFoundIsNeverClaimedForMissingStoredOwner() {
        when(store.account(ACCOUNT)).thenReturn(Optional.of(integration("CONNECTED", NOW.plusSeconds(86400), null)));
        inbox.accept(envelope(event()));
        assertThat(logs()).anyMatch(value -> value.contains("INSTAGRAM_SELLER_RESOLUTION") && value.contains("result=NOT_FOUND"));
        assertThat(logs()).noneMatch(value -> value.contains("INSTAGRAM_SELLER_RESOLUTION") && value.contains("result=FOUND"));
        assertThat(committed).isTrue(); // Diagnostics do not add a new business filter.
    }

    private ObjectNode event() {
        ObjectNode event = mapper.createObjectNode();
        event.putObject("sender").put("id", SENDER); event.putObject("recipient").put("id", ACCOUNT);
        event.put("timestamp", NOW.toEpochMilli()); event.putObject("message").put("mid", MID).put("text", CONTENT);
        return event;
    }
    private ObjectNode envelope(ObjectNode event) {
        ObjectNode root = mapper.createObjectNode().put("object", "instagram");
        ObjectNode entry = root.putArray("entry").addObject().put("id", ACCOUNT);
        if (event != null) entry.putArray("messaging").add(event);
        return root;
    }
    private SellerIntegrationStore.Integration integration(String status, Instant expires, UUID owner) {
        return new SellerIntegrationStore.Integration(integrationId, owner, ACCOUNT, "private-user", "BUSINESS", "private-encrypted-token",
                expires, InstagramApiClient.SCOPES, status, 3, NOW, 9);
    }
    private List<String> logs() { return captured.list.stream().map(ILoggingEvent::getFormattedMessage).toList(); }
}
