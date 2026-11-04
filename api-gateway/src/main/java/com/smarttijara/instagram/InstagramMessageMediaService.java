package com.smarttijara.instagram;

import com.smarttijara.conversation.ConversationMediaRepository;
import com.smarttijara.conversation.ConversationService;
import com.smarttijara.storage.ConversationMediaStorage;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Service
@Slf4j
public class InstagramMessageMediaService {
    private final JdbcTemplate jdbc;
    private final InstagramMediaUrlPolicy policy;
    private final ConversationMediaStorage storage;
    private final IntegrationTokenCipher cipher;
    private final ConversationService conversations;
    private final InstagramProperties properties;
    private final Clock clock;
    private final TransactionTemplate transaction;
    private final AtomicBoolean draining = new AtomicBoolean();

    public InstagramMessageMediaService(JdbcTemplate jdbc, InstagramMediaUrlPolicy policy,
            ConversationMediaStorage storage, IntegrationTokenCipher cipher, @Lazy ConversationService conversations,
            InstagramProperties properties, Clock clock, PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.policy = policy;
        this.storage = storage;
        this.cipher = cipher;
        this.conversations = conversations;
        this.properties = properties;
        this.clock = clock;
        this.transaction = new TransactionTemplate(transactions);
    }

    @Async("webhookExecutor")
    @Scheduled(fixedDelayString = "${smarttijara.instagram.media-poll-ms:2000}")
    public void poll() {
        if (!properties.isEnabled() || !properties.isMediaEnabled() || !draining.compareAndSet(false, true)) return;
        try {
            expire();
            for (int count = 0; count < 10; count++) {
                Job job = claim();
                if (job == null) break;
                resolve(job);
            }
        } catch (RuntimeException failure) {
            log.warn("event=INSTAGRAM_MEDIA_FAILED reason=MEDIA_DISPATCH_UNAVAILABLE");
        } finally { draining.set(false); }
    }

    Job claim() {
        return transaction.execute(status -> {
            UUID owner = UUID.randomUUID();
            List<Job> jobs = jdbc.query("""
                    WITH candidate AS (
                        SELECT a.id FROM conversation_message_attachments a
                        JOIN conversation_messages m ON m.id=a.message_id
                        JOIN conversations c ON c.id=m.conversation_id
                        WHERE c.channel='INSTAGRAM' AND a.source_locator IS NOT NULL AND a.attempt_count<3
                            AND a.available_at<=now() AND (a.status='PENDING' OR (a.status='PROCESSING' AND a.lease_until<now()))
                        ORDER BY a.available_at,a.id FOR UPDATE OF a SKIP LOCKED LIMIT 1
                    ), claimed AS (
                        UPDATE conversation_message_attachments a SET status='PROCESSING',lease_owner=?,
                            lease_until=now()+interval '2 minutes',attempt_count=attempt_count+1,revision=revision+1,updated_at=now()
                        FROM candidate WHERE a.id=candidate.id RETURNING a.*
                    ) SELECT a.id,a.source_locator,a.lease_owner,a.attempt_count,m.seller_id,m.conversation_id,m.provider_message_id
                    FROM claimed a JOIN conversation_messages m ON m.id=a.message_id
                    """, (row, index) -> new Job(row.getObject("id", UUID.class), row.getObject("seller_id", UUID.class),
                    row.getObject("conversation_id", UUID.class), row.getString("provider_message_id"), row.getString("source_locator"),
                    row.getObject("lease_owner", UUID.class), row.getInt("attempt_count")), owner);
            if (jobs.isEmpty()) return null;
            Job job = jobs.get(0);
            conversations.publishProviderMediaUpdate(job.sellerId(), job.conversationId(), job.messageId());
            return job;
        });
    }

    void resolve(Job job) {
        log.info("event=INSTAGRAM_MEDIA_RECEIVED attachment_id={} conversation_id={}", job.id(), job.conversationId());
        String uploadedReference = null;
        try {
            String locator = cipher.decrypt(job.locator(), ConversationMediaRepository.context(job.id()));
            var image = policy.download(locator, true);
            String reference = storage.store(job.owner(), image.bytes(), image.mimeType());
            uploadedReference = reference;
            Instant expiry = Instant.now(clock).plus(properties.getMediaRetentionDays(), ChronoUnit.DAYS);
            Boolean saved = transaction.execute(status -> {
                int changed = jdbc.update("""
                        UPDATE conversation_message_attachments SET status='READY',storage_ref=?,mime_type=?,size_bytes=?,
                            source_locator=NULL,failure_reason=NULL,lease_owner=NULL,lease_until=NULL,expires_at=?,revision=revision+1,updated_at=now()
                        WHERE id=? AND status='PROCESSING' AND lease_owner=? AND lease_until>now()
                        """, reference, image.mimeType(), (long) image.bytes().length, Timestamp.from(expiry), job.id(), job.owner());
                if (changed == 1) {
                    conversations.publishProviderMediaUpdate(job.sellerId(), job.conversationId(), job.messageId());
                    log.info("event=INSTAGRAM_MEDIA_STORED attachment_id={} result=READY", job.id());
                    log.info("event=INSTAGRAM_MEDIA_RENDER_READY attachment_id={} result=READY", job.id());
                }
                return changed == 1;
            });
            if (!Boolean.TRUE.equals(saved)) storage.delete(reference);
        } catch (InstagramMediaUrlPolicy.MediaFailure failure) {
            fail(job, failure.reason(), failure.retryable());
        } catch (RuntimeException failure) {
            preserveKnownUpload(uploadedReference);
            fail(job, "MEDIA_STORAGE_UNAVAILABLE", true);
        }
    }

    private void preserveKnownUpload(String reference) {
        if (reference == null) return;
        try {
            jdbc.update("""
                    INSERT INTO conversation_media_deletions(storage_ref,available_at)
                    VALUES (?,now()+interval '3 minutes') ON CONFLICT (storage_ref) DO NOTHING
                    """, reference);
        } catch (RuntimeException failure) {
            log.warn("event=INSTAGRAM_MEDIA_FAILED reason=MEDIA_CLEANUP_RESERVATION_UNAVAILABLE");
        }
    }

    private void fail(Job job, String reason, boolean retryable) {
        boolean retry = retryable && job.attempts() < 3;
        String next = retry ? "PENDING" : "MEDIA_EXPIRED".equals(reason) ? "EXPIRED" : "FAILED";
        transaction.executeWithoutResult(status -> {
            int changed = jdbc.update("""
                    UPDATE conversation_message_attachments SET status=?,failure_reason=?,lease_owner=NULL,lease_until=NULL,
                        source_locator=CASE WHEN ? THEN source_locator ELSE NULL END,
                        available_at=now()+interval '30 seconds' * ?,revision=revision+1,updated_at=now()
                    WHERE id=? AND status='PROCESSING' AND lease_owner=? AND lease_until>now()
                    """, next, reason, retry, job.attempts(), job.id(), job.owner());
            if (changed == 1) conversations.publishProviderMediaUpdate(job.sellerId(), job.conversationId(), job.messageId());
        });
        log.info("event=INSTAGRAM_MEDIA_FAILED attachment_id={} result={} reason={}", job.id(), next, reason);
    }

    private void expire() {
        transaction.executeWithoutResult(status -> {
            List<Job> expired = jdbc.query("""
                    UPDATE conversation_message_attachments a SET status='EXPIRED',failure_reason='RETENTION_EXPIRED',
                        revision=revision+1,updated_at=now() FROM conversation_messages m
                    WHERE a.message_id=m.id AND a.status='READY' AND a.expires_at<=now()
                    RETURNING a.id,m.seller_id,m.conversation_id,m.provider_message_id,a.source_locator,a.lease_owner,a.attempt_count
                    """, (row, index) -> new Job(row.getObject("id", UUID.class), row.getObject("seller_id", UUID.class),
                    row.getObject("conversation_id", UUID.class), row.getString("provider_message_id"), null, null, 0));
            for (Job job : expired) conversations.publishProviderMediaUpdate(job.sellerId(), job.conversationId(), job.messageId());
            List<Job> abandoned = jdbc.query("""
                    UPDATE conversation_message_attachments a SET status='FAILED',failure_reason='MEDIA_ATTEMPTS_EXHAUSTED',
                        source_locator=NULL,lease_owner=NULL,lease_until=NULL,revision=revision+1,updated_at=now()
                    FROM conversation_messages m WHERE a.message_id=m.id AND a.status='PROCESSING' AND a.lease_until<now() AND a.attempt_count>=3
                    RETURNING a.id,m.seller_id,m.conversation_id,m.provider_message_id
                    """, (row, index) -> new Job(row.getObject("id", UUID.class), row.getObject("seller_id", UUID.class),
                    row.getObject("conversation_id", UUID.class), row.getString("provider_message_id"), null, null, 0));
            for (Job job : abandoned) conversations.publishProviderMediaUpdate(job.sellerId(), job.conversationId(), job.messageId());
            jdbc.update("""
                    INSERT INTO conversation_media_deletions(storage_ref)
                    SELECT DISTINCT storage_ref FROM conversation_message_attachments
                    WHERE status='EXPIRED' AND storage_ref IS NOT NULL AND product_id IS NULL
                    ON CONFLICT (storage_ref) DO NOTHING
                    """);
            jdbc.update("""
                    UPDATE conversation_message_attachments SET storage_ref=NULL
                    WHERE status='EXPIRED' AND storage_ref IS NOT NULL AND product_id IS NULL
                    """);
        });
        for (int count = 0; count < 20; count++) {
            UUID owner = UUID.randomUUID();
            List<String> claimed = transaction.execute(status -> jdbc.query("""
                    WITH candidate AS (
                        SELECT d.storage_ref FROM conversation_media_deletions d WHERE d.available_at<=now()
                            AND NOT EXISTS (SELECT 1 FROM conversation_message_attachments a WHERE a.storage_ref=d.storage_ref)
                        ORDER BY d.available_at,d.storage_ref FOR UPDATE OF d SKIP LOCKED LIMIT 1
                    ) UPDATE conversation_media_deletions d SET lease_owner=?,available_at=now()+interval '2 minutes',
                        attempt_count=attempt_count+1 FROM candidate WHERE d.storage_ref=candidate.storage_ref
                    RETURNING d.storage_ref
                    """, (row, index) -> row.getString("storage_ref"), owner));
            if (claimed == null || claimed.isEmpty()) break;
            String reference = claimed.get(0);
            try {
                storage.delete(reference);
                jdbc.update("DELETE FROM conversation_media_deletions WHERE storage_ref=? AND lease_owner=?", reference, owner);
            } catch (RuntimeException failure) {
                jdbc.update("""
                        UPDATE conversation_media_deletions SET lease_owner=NULL,available_at=now()+interval '1 minute'
                        WHERE storage_ref=? AND lease_owner=?
                        """, reference, owner);
                log.warn("event=INSTAGRAM_MEDIA_FAILED reason=MEDIA_RETENTION_DELETE_UNAVAILABLE");
            }
        }
    }

    public Access access(UUID sellerId, UUID conversationId, UUID attachmentId) {
        List<ReadMedia> rows = jdbc.query("""
                SELECT a.status,a.storage_ref,a.mime_type,a.expires_at,a.product_id FROM conversation_message_attachments a
                JOIN conversation_messages m ON m.id=a.message_id JOIN conversations c ON c.id=m.conversation_id
                WHERE a.id=? AND m.seller_id=? AND m.conversation_id=? AND c.channel='INSTAGRAM'
                """, (row, index) -> new ReadMedia(row.getString("status"), row.getString("storage_ref"), row.getString("mime_type"),
                row.getTimestamp("expires_at") == null ? null : row.getTimestamp("expires_at").toInstant(), row.getObject("product_id", UUID.class)),
                attachmentId, sellerId, conversationId);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "MEDIA_NOT_FOUND");
        ReadMedia media = rows.get(0);
        if (!"READY".equals(media.status()) || media.expiry() != null && !media.expiry().isAfter(Instant.now(clock)))
            throw new ResponseStatusException(HttpStatus.GONE, "MEDIA_UNAVAILABLE");
        Instant until = Instant.now(clock).plusSeconds(properties.getMediaAccessSeconds());
        if (media.expiry() != null && media.expiry().isBefore(until)) until = media.expiry();
        if (media.productId() != null) return new Access(media.reference(), until);
        try { return new Access(storage.read(media.reference(), media.mimeType(), until), until); }
        catch (RuntimeException failure) { throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "MEDIA_ACCESS_UNAVAILABLE"); }
    }

    public record Access(String url, Instant expiresAt) {}
    record Job(UUID id, UUID sellerId, UUID conversationId, String messageId, String locator, UUID owner, int attempts) {
        @Override public String toString() { return "MediaJob[id=" + id + "]"; }
    }
    private record ReadMedia(String status, String reference, String mimeType, Instant expiry, UUID productId) {}
}
