package com.smarttijara.instagram;

import com.fasterxml.jackson.databind.JsonNode;
import com.smarttijara.conversation.ConversationService;
import com.smarttijara.conversation.ConversationMediaRepository;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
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

    @org.springframework.beans.factory.annotation.Autowired
    public void setIntegrations(InstagramIntegrationService integrations) { this.integrations=integrations; }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setMedia(ConversationMediaRepository media) { this.media = media; }

    public void accept(JsonNode root) {
        accept(root, InstagramConnectionMode.INSTAGRAM_LOGIN);
    }

    public void accept(JsonNode root, InstagramConnectionMode source) {
        if (source == null) throw new IllegalArgumentException("Instagram delivery source is required.");
        if (!"instagram".equals(root.path("object").asText()) || !root.path("entry").isArray()) {
            InstagramWebhookTrace.step(InstagramWebhookTrace.Stage.WEBHOOK_EVENT_CLASSIFIED,
                    InstagramWebhookTrace.Result.INVALID, InstagramWebhookTrace.Reason.INVALID_ENVELOPE);
            throw new IllegalArgumentException("Invalid Instagram envelope.");
        }
        if (source == InstagramConnectionMode.UNIFIED_LOGIN && !properties.isUnifiedEnabled()) return;
        if (root.path("entry").isEmpty()) InstagramWebhookTrace.step(InstagramWebhookTrace.Stage.WEBHOOK_EVENT_CLASSIFIED,
                InstagramWebhookTrace.Result.EMPTY_ENVELOPE);
        List<InstagramWebhookTrace.Result> persistence = new ArrayList<>();
        try {
            new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
                for (JsonNode entry : root.path("entry")) {
                    classify(entry);
                    String account = entry.path("id").asText("");
                    var integration = store.account(account).orElse(null);
                    // The integration lock serializes admission with source-epoch changes. No conversation
                    // locks are taken here; the asynchronous drainer keeps its existing lock order.
                    if (integration != null) integration = store.lockIngress(integration);
                    if (integration == null) {
                        InstagramWebhookTrace.step(InstagramWebhookTrace.Stage.ACCOUNT_RESOLUTION,
                                InstagramWebhookTrace.Result.NOT_FOUND, InstagramWebhookTrace.Reason.UNKNOWN_ACCOUNT);
                        skipped(InstagramWebhookTrace.Reason.UNKNOWN_ACCOUNT); continue;
                    }
                    InstagramWebhookTrace.step(InstagramWebhookTrace.Stage.ACCOUNT_RESOLUTION, InstagramWebhookTrace.Result.FOUND);
                    // A candidate can prove receipt while legacy credentials are disconnected or expired.
                    // Its business events remain suppressed until explicit activation selects this source.
                    if (source == InstagramConnectionMode.INSTAGRAM_LOGIN && !"CONNECTED".equals(integration.status())) {
                        skipped(InstagramWebhookTrace.Reason.DISCONNECTED_INTEGRATION); continue;
                    }
                    if (source == InstagramConnectionMode.INSTAGRAM_LOGIN && expired(integration)) {
                        skipped(InstagramWebhookTrace.Reason.EXPIRED_TOKEN); continue;
                    }
                    InstagramWebhookTrace.step(InstagramWebhookTrace.Stage.SELLER_RESOLUTION,
                            integration.sellerId() == null ? InstagramWebhookTrace.Result.NOT_FOUND : InstagramWebhookTrace.Result.FOUND);
                    if (!entry.path("messaging").iterator().hasNext()) skipped(InstagramWebhookTrace.Reason.NO_MESSAGING_EVENTS);
                    for (JsonNode event : entry.path("messaging")) {
                        JsonNode message = event.path("message");
                        var classified = InstagramInboundClassifier.classify(event);
                        InstagramInboundClassifier.trace(event, classified);
                        if (!message.isObject()) { skipped(InstagramWebhookTrace.Reason.NO_MESSAGE); continue; }
                        if (classified.metadata().kind() == InstagramSourceMetadata.Kind.IGNORED_EVENT) {
                            skipped(switch (classified.metadata().subtype()) {
                                case ECHO -> InstagramWebhookTrace.Reason.ECHO;
                                case DELETED -> InstagramWebhookTrace.Reason.DELETED;
                                case SELF -> InstagramWebhookTrace.Reason.SELF;
                                default -> InstagramWebhookTrace.Reason.EMPTY_CONTENT;
                            });
                            continue;
                        }
                        String sender = event.path("sender").path("id").asText("");
                        String recipient = event.path("recipient").path("id").asText("");
                        String mid = message.path("mid").asText("");
                        if (!account.equals(recipient) || account.equals(sender) || !sender.matches("[0-9]{1,80}")) {
                            skipped(InstagramWebhookTrace.Reason.INVALID_ADDRESSING); continue;
                        }
                        if (mid.isBlank() || mid.length() > 512) { skipped(InstagramWebhookTrace.Reason.INVALID_MESSAGE_ID); continue; }
                        String content = classified.content();
                        if (content.length() > 16000) content = content.substring(0, 16000);
                        long millis = event.path("timestamp").asLong();
                        if (millis <= 0 || millis > Instant.now(clock).plusSeconds(60).toEpochMilli()) {
                            skipped(InstagramWebhookTrace.Reason.INVALID_TIMESTAMP); continue;
                        }
                        Instant occurredAt = Instant.ofEpochMilli(millis);
                        if (source == InstagramConnectionMode.UNIFIED_LOGIN) store.observeUnifiedWebhook(integration, occurredAt);
                        if (!"CONNECTED".equals(integration.status())) {
                            skipped(InstagramWebhookTrace.Reason.DISCONNECTED_INTEGRATION); continue;
                        }
                        if (expired(integration)) { skipped(InstagramWebhookTrace.Reason.EXPIRED_TOKEN); continue; }
                        if (!store.admitSource(integration, source, occurredAt)) {
                            skipped(InstagramWebhookTrace.Reason.INACTIVE_SOURCE); continue;
                        }
                        int inserted = jdbc.update("""
                                INSERT INTO provider_webhook_inbox(integration_id,integration_generation,provider_message_id,sender_id,content,occurred_at,
                                    source_kind,source_subtype,attachment_count,attachment_descriptors,source_connection_mode)
                                VALUES(?,?,?,?,?,?,?,?,?,?::jsonb,?) ON CONFLICT(integration_id,provider_message_id) DO NOTHING
                                """, integration.id(), integration.generation(), mid, sender, content, Timestamp.from(occurredAt),
                                classified.metadata().kind().name(), classified.metadata().subtype().name(), classified.metadata().attachmentCount(),
                                media == null ? null : media.seal(classified.attachments()),source.name());
                        persistence.add(inserted == 0 ? InstagramWebhookTrace.Result.DUPLICATE : InstagramWebhookTrace.Result.SAVED);
                    }
                }
            });
            for (var result : persistence) {
                InstagramWebhookTrace.step(InstagramWebhookTrace.Stage.INBOX_PERSISTENCE, result);
                metrics.counter("instagram.webhook.persistence", "result", result.name().toLowerCase(java.util.Locale.ROOT)).increment();
            }
        } catch (RuntimeException e) {
            InstagramWebhookTrace.step(InstagramWebhookTrace.Stage.INBOX_PERSISTENCE,
                    InstagramWebhookTrace.Result.FAILED, InstagramWebhookTrace.Reason.PERSISTENCE_ERROR);
            throw e;
        }
        metrics.counter("instagram.webhook.received").increment();
    }

    private boolean expired(SellerIntegrationStore.Integration integration) {
        return !integration.nonExpiring()
                && (integration.expiresAt() == null || !integration.expiresAt().isAfter(Instant.now(clock)));
    }

    private void skipped(InstagramWebhookTrace.Reason reason) {
        metrics.counter("instagram.webhook.skipped", "reason", reason.name().toLowerCase(java.util.Locale.ROOT)).increment();
        InstagramWebhookTrace.step(InstagramWebhookTrace.Stage.WEBHOOK_EVENT_SKIPPED, InstagramWebhookTrace.Result.SKIPPED, reason);
    }

    private static void classify(JsonNode entry) {
        boolean classified = false;
        for (JsonNode event : entry.path("messaging")) {
            JsonNode message = event.path("message");
            InstagramWebhookTrace.Result result;
            if (!message.isObject()) result = InstagramWebhookTrace.Result.NON_MESSAGE_MESSAGING_EVENT;
            else if (message.path("is_echo").asBoolean()) result = InstagramWebhookTrace.Result.ECHO_MESSAGE_EVENT;
            else if (message.path("is_deleted").asBoolean()) result = InstagramWebhookTrace.Result.DELETED_MESSAGE_EVENT;
            else if (message.path("is_self").asBoolean()) result = InstagramWebhookTrace.Result.SELF_MESSAGE_EVENT;
            else result = InstagramWebhookTrace.Result.MESSAGE_EVENT;
            InstagramWebhookTrace.step(InstagramWebhookTrace.Stage.WEBHOOK_EVENT_CLASSIFIED, result);
            classified = true;
        }
        for (JsonNode change : entry.path("changes")) {
            InstagramWebhookTrace.step(InstagramWebhookTrace.Stage.WEBHOOK_EVENT_CLASSIFIED,
                    "messages".equals(change.path("field").asText("")) ? InstagramWebhookTrace.Result.CHANGES_MESSAGES_EVENT
                            : InstagramWebhookTrace.Result.CHANGES_OTHER_EVENT);
            classified = true;
        }
        if (!classified) InstagramWebhookTrace.step(InstagramWebhookTrace.Stage.WEBHOOK_EVENT_CLASSIFIED, InstagramWebhookTrace.Result.NO_EVENTS);
    }

    @Async("webhookExecutor")
    @Scheduled(fixedDelayString = "${smarttijara.instagram.inbox-delay-ms:1000}")
    public void drain() {
        if (!properties.isEnabled() || !draining.compareAndSet(false, true)) return;
        try {
            for (int i = 0; i < 50; i++) {
                Long[] claimedId = {null};
                try {
                    Boolean found = new TransactionTemplate(transactionManager).execute(tx -> {
                        var rows = jdbc.queryForList("SELECT * FROM provider_webhook_inbox WHERE status='PENDING' AND available_at<=NOW() ORDER BY id LIMIT 1 FOR UPDATE SKIP LOCKED");
                        if (rows.isEmpty()) return false;
                        Map<String, Object> row = rows.get(0);
                        long id = ((Number) row.get("id")).longValue(); claimedId[0] = id;
                        UUID integrationId = (UUID) row.get("integration_id");
                        // Read connection state before dispatch; no integration lock is held while the conversation is locked.
                        // This avoids deadlock when an outbound authorization failure clears credentials in REQUIRES_NEW.
                        var connections = jdbc.queryForList("SELECT seller_id,status,connection_generation,token_expires_at,token_non_expiring,connection_mode FROM seller_integrations WHERE id=?", integrationId);
                        if (connections.isEmpty() || !"CONNECTED".equals(connections.get(0).get("status"))
                                || !row.get("integration_generation").equals(connections.get(0).get("connection_generation"))
                                || (!Boolean.TRUE.equals(connections.get(0).get("token_non_expiring"))
                                    && (connections.get(0).get("token_expires_at") == null
                                        || !((Timestamp) connections.get(0).get("token_expires_at")).toInstant().isAfter(Instant.now(clock))))) {
                            jdbc.update("UPDATE provider_webhook_inbox SET status='IGNORED',content='',attachment_descriptors=NULL WHERE id=?", id); return true;
                        }
                        UUID sellerId = (UUID) connections.get(0).get("seller_id");
                        String eventSource=(String)row.getOrDefault("source_connection_mode","INSTAGRAM_LOGIN");
                        String activeSource=(String)connections.get(0).getOrDefault("connection_mode","INSTAGRAM_LOGIN");
                        if (!eventSource.equals(activeSource) && (integrations==null || !integrations.verifyRecipient(sellerId,
                                ((Number)connections.get(0).get("connection_generation")).longValue(),(String)row.get("sender_id"))))
                            throw new IllegalStateException("Instagram participant identity is not verified.");
                        var metadata = InstagramSourceMetadata.fromStored((String) row.get("source_kind"),
                                (String) row.get("source_subtype"), row.get("attachment_count") == null ? null
                                        : ((Number) row.get("attachment_count")).intValue(), (String) row.get("content"));
                        var conversation = conversations.recordProviderMessage(sellerId, integrationId, "INSTAGRAM", (String) row.get("sender_id"),
                                (String) row.get("provider_message_id"), (String) row.get("content"), "CUSTOMER", ((Timestamp) row.get("occurred_at")).toInstant(), metadata);
                        if (media != null && conversation != null && row.get("attachment_descriptors") != null)
                            media.attachInbound(sellerId, conversation.id(), (String) row.get("provider_message_id"), row.get("attachment_descriptors").toString());
                        jdbc.update("UPDATE provider_webhook_inbox SET status='PROCESSED',content='',attachment_descriptors=NULL WHERE id=?", id);
                        metrics.counter("instagram.message.processed").increment();
                        return true;
                    });
                    if (!Boolean.TRUE.equals(found)) break;
                } catch (RuntimeException e) {
                    if (claimedId[0] != null) jdbc.update("""
                            UPDATE provider_webhook_inbox SET attempts=attempts+1,status=CASE WHEN attempts>=4 THEN 'FAILED' ELSE 'PENDING' END,
                            available_at=NOW()+INTERVAL '30 seconds' * POWER(2,LEAST(attempts,5)) WHERE id=? AND status='PENDING'
                            """, claimedId[0]);
                    metrics.counter("instagram.webhook.failed").increment();
                    log.warn("event=instagram_webhook_processing_failed provider=INSTAGRAM"); break;
                }
            }
        } finally { draining.set(false); }
    }
}
