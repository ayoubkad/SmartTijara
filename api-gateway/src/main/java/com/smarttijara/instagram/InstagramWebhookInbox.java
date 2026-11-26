package com.smarttijara.instagram;

import com.fasterxml.jackson.databind.JsonNode;
import com.smarttijara.conversation.ConversationDTOs;
import com.smarttijara.conversation.ConversationMediaRepository;
import com.smarttijara.conversation.ConversationService;
import com.smarttijara.notification.SellerNotificationService;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Slf4j
@Service
@RequiredArgsConstructor
public class InstagramWebhookInbox {
    private final JdbcTemplate jdbc;
    private final SellerIntegrationStore store;
    private final ConversationService conversations;
    private final PlatformTransactionManager transactionManager;
    private final MeterRegistry metrics;
    private final Clock clock;
    private final InstagramProperties properties;
    private final AtomicBoolean draining = new AtomicBoolean();
    private ConversationMediaRepository media;
    private InstagramIntegrationService integrations;
    private SellerNotificationService sellerNotifications;

    @Autowired
    public void setIntegrations(InstagramIntegrationService integrations) {
        this.integrations = integrations;
    }

    @Autowired(required = false)
    public void setMedia(ConversationMediaRepository media) {
        this.media = media;
    }

    @Autowired(required = false)
    public void setSellerNotifications(SellerNotificationService sellerNotifications) {
        this.sellerNotifications = sellerNotifications;
    }

    private record EntryContext(
            JsonNode entry,
            InstagramConnectionMode source,
            List<InstagramWebhookTrace.Result> persistence
    ) {}

    private record MessagingEventContext(
            JsonNode event,
            String account,
            SellerIntegrationStore.Integration integration,
            InstagramConnectionMode source,
            List<InstagramWebhookTrace.Result> persistence
    ) {}

    private record AcceptedEventPayload(
            MessagingEventContext eventCtx,
            InstagramInboundClassifier.Classified classified,
            String mid,
            String sender,
            String content,
            Instant occurredAt
    ) {}

    public void accept(JsonNode root) {
        accept(root, InstagramConnectionMode.INSTAGRAM_LOGIN);
    }

    public void accept(JsonNode root, InstagramConnectionMode source) {
        if (source == null) {
            throw new IllegalArgumentException("Instagram delivery source is required.");
        }
        validateEnvelope(root);
        if (source == InstagramConnectionMode.UNIFIED_LOGIN && !properties.isUnifiedEnabled()) {
            return;
        }
        if (root.path("entry").isEmpty()) {
            InstagramWebhookTrace.step(
                    InstagramWebhookTrace.Stage.WEBHOOK_EVENT_CLASSIFIED,
                    InstagramWebhookTrace.Result.EMPTY_ENVELOPE);
        }
        List<InstagramWebhookTrace.Result> persistence = persistEnvelopeEntries(root, source);
        recordPersistenceResults(persistence);
        metrics.counter("instagram.webhook.received").increment();
    }

    private static void validateEnvelope(JsonNode root) {
        if ("instagram".equals(root.path("object").asText()) && root.path("entry").isArray()) {
            return;
        }
        InstagramWebhookTrace.step(
                InstagramWebhookTrace.Stage.WEBHOOK_EVENT_CLASSIFIED,
                InstagramWebhookTrace.Result.INVALID,
                InstagramWebhookTrace.Reason.INVALID_ENVELOPE);
        throw new IllegalArgumentException("Invalid Instagram envelope.");
    }

    private List<InstagramWebhookTrace.Result> persistEnvelopeEntries(
            JsonNode root, InstagramConnectionMode source) {
        List<InstagramWebhookTrace.Result> persistence = new ArrayList<>();
        try {
            new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
                for (JsonNode entry : root.path("entry")) {
                    processEntry(new EntryContext(entry, source, persistence));
                }
            });
            return persistence;
        } catch (RuntimeException e) {
            InstagramWebhookTrace.step(
                    InstagramWebhookTrace.Stage.INBOX_PERSISTENCE,
                    InstagramWebhookTrace.Result.FAILED,
                    InstagramWebhookTrace.Reason.PERSISTENCE_ERROR);
            throw e;
        }
    }

    private void recordPersistenceResults(List<InstagramWebhookTrace.Result> persistence) {
        for (var result : persistence) {
            InstagramWebhookTrace.step(InstagramWebhookTrace.Stage.INBOX_PERSISTENCE, result);
            metrics.counter("instagram.webhook.persistence", "result", result.name().toLowerCase(Locale.ROOT))
                    .increment();
        }
    }

    private void processEntry(EntryContext ctx) {
        classify(ctx.entry());
        String account = ctx.entry().path("id").asText("");
        SellerIntegrationStore.Integration integration = resolveAndLockIntegration(account);
        if (integration == null || !isLegacyEntryEligible(ctx.source(), integration)) {
            return;
        }
        InstagramWebhookTrace.step(
                InstagramWebhookTrace.Stage.SELLER_RESOLUTION,
                integration.sellerId() == null
                        ? InstagramWebhookTrace.Result.NOT_FOUND
                        : InstagramWebhookTrace.Result.FOUND);
        if (!ctx.entry().path("messaging").iterator().hasNext()) {
            skipped(InstagramWebhookTrace.Reason.NO_MESSAGING_EVENTS);
        }
        for (JsonNode event : ctx.entry().path("messaging")) {
            processMessagingEvent(new MessagingEventContext(
                    event, account, integration, ctx.source(), ctx.persistence()));
        }
    }

    private SellerIntegrationStore.Integration resolveAndLockIntegration(String account) {
        var integration = store.account(account).orElse(null);
        // The integration lock serializes admission with source-epoch changes. No conversation
        // locks are taken here; the asynchronous drainer keeps its existing lock order.
        if (integration != null) {
            integration = store.lockIngress(integration);
        }
        if (integration == null) {
            InstagramWebhookTrace.step(
                    InstagramWebhookTrace.Stage.ACCOUNT_RESOLUTION,
                    InstagramWebhookTrace.Result.NOT_FOUND,
                    InstagramWebhookTrace.Reason.UNKNOWN_ACCOUNT);
            skipped(InstagramWebhookTrace.Reason.UNKNOWN_ACCOUNT);
            return null;
        }
        InstagramWebhookTrace.step(InstagramWebhookTrace.Stage.ACCOUNT_RESOLUTION, InstagramWebhookTrace.Result.FOUND);
        return integration;
    }

    // A candidate can prove receipt while legacy credentials are disconnected or expired.
    // Its business events remain suppressed until explicit activation selects this source.
    private boolean isLegacyEntryEligible(
            InstagramConnectionMode source, SellerIntegrationStore.Integration integration) {
        if (source != InstagramConnectionMode.INSTAGRAM_LOGIN) return true;
        return checkConnectedAndUnexpired(integration);
    }

    private boolean checkConnectedAndUnexpired(SellerIntegrationStore.Integration integration) {
        if (!"CONNECTED".equals(integration.status())) {
            skipped(InstagramWebhookTrace.Reason.DISCONNECTED_INTEGRATION);
            return false;
        }
        if (expired(integration)) {
            skipped(InstagramWebhookTrace.Reason.EXPIRED_TOKEN);
            return false;
        }
        return true;
    }

    private void processMessagingEvent(MessagingEventContext ctx) {
        var classified = InstagramInboundClassifier.classify(ctx.event());
        InstagramInboundClassifier.trace(ctx.event(), classified);
        AcceptedEventPayload accepted = validateAndExtractPayload(ctx, classified);
        if (accepted == null) return;
        if (ctx.source() == InstagramConnectionMode.UNIFIED_LOGIN) {
            store.observeUnifiedWebhook(ctx.integration(), accepted.occurredAt());
        }
        if (!checkConnectedAndUnexpired(ctx.integration())) return;
        if (!store.admitSource(ctx.integration(), ctx.source(), accepted.occurredAt())) {
            skipped(InstagramWebhookTrace.Reason.INACTIVE_SOURCE);
            return;
        }
        insertInboxEvent(accepted);
    }

    private AcceptedEventPayload validateAndExtractPayload(
            MessagingEventContext ctx, InstagramInboundClassifier.Classified classified) {
        JsonNode message = ctx.event().path("message");
        if (!message.isObject()) {
            skipped(InstagramWebhookTrace.Reason.NO_MESSAGE);
            return null;
        }
        if (classified.metadata().kind() == InstagramSourceMetadata.Kind.IGNORED_EVENT) {
            skipped(ignoredReason(classified.metadata().subtype()));
            return null;
        }
        return validateAddressingAndTimestamp(ctx, classified, message);
    }

    private AcceptedEventPayload validateAddressingAndTimestamp(
            MessagingEventContext ctx,
            InstagramInboundClassifier.Classified classified,
            JsonNode message) {
        String sender = ctx.event().path("sender").path("id").asText("");
        String recipient = ctx.event().path("recipient").path("id").asText("");
        if (!isValidAddressing(ctx.account(), sender, recipient)) {
            skipped(InstagramWebhookTrace.Reason.INVALID_ADDRESSING);
            return null;
        }
        String mid = message.path("mid").asText("");
        if (mid.isBlank() || mid.length() > 512) {
            skipped(InstagramWebhookTrace.Reason.INVALID_MESSAGE_ID);
            return null;
        }
        Instant occurredAt = parseValidTimestamp(ctx.event());
        if (occurredAt == null) {
            skipped(InstagramWebhookTrace.Reason.INVALID_TIMESTAMP);
            return null;
        }
        String content = truncateContent(classified.content());
        return new AcceptedEventPayload(ctx, classified, mid, sender, content, occurredAt);
    }

    private static InstagramWebhookTrace.Reason ignoredReason(InstagramSourceMetadata.Subtype subtype) {
        return switch (subtype) {
            case ECHO -> InstagramWebhookTrace.Reason.ECHO;
            case DELETED -> InstagramWebhookTrace.Reason.DELETED;
            case SELF -> InstagramWebhookTrace.Reason.SELF;
            default -> InstagramWebhookTrace.Reason.EMPTY_CONTENT;
        };
    }

    private static boolean isValidAddressing(String account, String sender, String recipient) {
        if (!account.equals(recipient) || account.equals(sender)) return false;
        return sender.matches("[0-9]{1,80}");
    }

    private Instant parseValidTimestamp(JsonNode event) {
        long millis = event.path("timestamp").asLong();
        if (millis <= 0 || millis > Instant.now(clock).plusSeconds(60).toEpochMilli()) {
            return null;
        }
        return Instant.ofEpochMilli(millis);
    }

    private static String truncateContent(String content) {
        return content.length() > 16000 ? content.substring(0, 16000) : content;
    }

    private void insertInboxEvent(AcceptedEventPayload accepted) {
        var ctx = accepted.eventCtx();
        var metadata = accepted.classified().metadata();
        int inserted = jdbc.update("""
                INSERT INTO provider_webhook_inbox(integration_id,integration_generation,provider_message_id,sender_id,content,occurred_at,
                    source_kind,source_subtype,attachment_count,attachment_descriptors,source_connection_mode)
                VALUES(?,?,?,?,?,?,?,?,?,?::jsonb,?) ON CONFLICT(integration_id,provider_message_id) DO NOTHING
                """, ctx.integration().id(), ctx.integration().generation(), accepted.mid(), accepted.sender(),
                accepted.content(), Timestamp.from(accepted.occurredAt()),
                metadata.kind().name(), metadata.subtype().name(), metadata.attachmentCount(),
                media == null ? null : media.seal(accepted.classified().attachments()), ctx.source().name());
        ctx.persistence().add(inserted == 0
                ? InstagramWebhookTrace.Result.DUPLICATE
                : InstagramWebhookTrace.Result.SAVED);
    }

    private boolean expired(SellerIntegrationStore.Integration integration) {
        if (integration.nonExpiring()) return false;
        return integration.expiresAt() == null || !integration.expiresAt().isAfter(Instant.now(clock));
    }

    private void skipped(InstagramWebhookTrace.Reason reason) {
        metrics.counter("instagram.webhook.skipped", "reason", reason.name().toLowerCase(Locale.ROOT)).increment();
        InstagramWebhookTrace.step(InstagramWebhookTrace.Stage.WEBHOOK_EVENT_SKIPPED, InstagramWebhookTrace.Result.SKIPPED, reason);
    }

    private static void classify(JsonNode entry) {
        boolean messagingClassified = classifyMessagingEvents(entry.path("messaging"));
        boolean changesClassified = classifyChangeEvents(entry.path("changes"));
        if (!messagingClassified && !changesClassified) {
            InstagramWebhookTrace.step(
                    InstagramWebhookTrace.Stage.WEBHOOK_EVENT_CLASSIFIED,
                    InstagramWebhookTrace.Result.NO_EVENTS);
        }
    }

    private static boolean classifyMessagingEvents(JsonNode messaging) {
        boolean classified = false;
        for (JsonNode event : messaging) {
            InstagramWebhookTrace.step(
                    InstagramWebhookTrace.Stage.WEBHOOK_EVENT_CLASSIFIED,
                    classifyMessageResult(event.path("message")));
            classified = true;
        }
        return classified;
    }

    private static InstagramWebhookTrace.Result classifyMessageResult(JsonNode message) {
        if (!message.isObject()) return InstagramWebhookTrace.Result.NON_MESSAGE_MESSAGING_EVENT;
        if (message.path("is_echo").asBoolean()) return InstagramWebhookTrace.Result.ECHO_MESSAGE_EVENT;
        if (message.path("is_deleted").asBoolean()) return InstagramWebhookTrace.Result.DELETED_MESSAGE_EVENT;
        if (message.path("is_self").asBoolean()) return InstagramWebhookTrace.Result.SELF_MESSAGE_EVENT;
        return InstagramWebhookTrace.Result.MESSAGE_EVENT;
    }

    private static boolean classifyChangeEvents(JsonNode changes) {
        boolean classified = false;
        for (JsonNode change : changes) {
            InstagramWebhookTrace.Result result = "messages".equals(change.path("field").asText(""))
                    ? InstagramWebhookTrace.Result.CHANGES_MESSAGES_EVENT
                    : InstagramWebhookTrace.Result.CHANGES_OTHER_EVENT;
            InstagramWebhookTrace.step(InstagramWebhookTrace.Stage.WEBHOOK_EVENT_CLASSIFIED, result);
            classified = true;
        }
        return classified;
    }

    @Async("webhookExecutor")
    @Scheduled(fixedDelayString = "${smarttijara.instagram.inbox-delay-ms:1000}")
    public void drain() {
        if (!properties.isEnabled() || !draining.compareAndSet(false, true)) return;
        try {
            new InstagramWebhookDrainer(new InstagramWebhookDrainer.DrainDependencies(
                    jdbc, conversations, transactionManager, metrics, clock, media, integrations, sellerNotifications))
                    .drainBatch();
        } finally {
            draining.set(false);
        }
    }
}
