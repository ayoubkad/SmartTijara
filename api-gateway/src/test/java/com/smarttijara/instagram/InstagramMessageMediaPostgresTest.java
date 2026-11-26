package com.smarttijara.instagram;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.conversation.ConversationDTOs;
import com.smarttijara.conversation.ConversationMediaRepository;
import com.smarttijara.conversation.ConversationService;
import com.smarttijara.storage.ConversationMediaStorage;
import com.smarttijara.testsupport.TestFlywayPostgresConfiguration;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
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
class InstagramMessageMediaPostgresTest {
    @Container static final PostgreSQLContainer<?> postgres = com.smarttijara.testsupport.PgVectorPostgresContainer.create();
    @DynamicPropertySource static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;
    private UUID seller, integration, conversation, attachment;
    private final String message = "mid.synthetic.media";
    private final String locator = "https://lookaside.fbsbx.com/private-image?token=synthetic-secret";
    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
    private InstagramProperties properties;
    private ConversationMediaRepository media;
    private InstagramMessageMediaService service;
    private InstagramMediaUrlPolicy policy;
    private ConversationMediaStorage storage;
    private ConversationService conversations;

    @BeforeEach void seed() {
        seller = UUID.randomUUID(); integration = UUID.randomUUID(); conversation = UUID.randomUUID(); attachment = UUID.randomUUID();
        jdbc.update("INSERT INTO sellers(id,name,email,password,created_at,updated_at) VALUES (?,'Media test',?,'test',now(),now())",
                seller, seller + "@example.test");
        jdbc.update("INSERT INTO seller_integrations(id,seller_id,provider,provider_account_id,status) VALUES (?,?,'INSTAGRAM',?,'CONNECTED')",
                integration, seller, integration.toString());
        jdbc.update("""
                INSERT INTO conversations(id,seller_id,channel,integration_id,provider_external_id,status,priority_score,
                    last_activity,last_customer_message_at,created_at,updated_at)
                VALUES (?,?,'INSTAGRAM',?,'17841400000000001','AI_HANDLING',0,now(),now(),now(),now())
                """, conversation, seller, integration);
        jdbc.update("""
                INSERT INTO conversation_messages(seller_id,conversation_id,integration_id,provider_message_id,role,content,occurred_at)
                VALUES (?,?,?,?,'CUSTOMER','Image received',now())
                """, seller, conversation, integration, message);
        properties = new InstagramProperties();
        properties.setEnabled(true);
        properties.setEncryptionKey(Base64.getEncoder().encodeToString(new byte[32]));
        var cipher = new IntegrationTokenCipher(properties);
        media = new ConversationMediaRepository(jdbc, mapper, cipher);
        policy = mock(InstagramMediaUrlPolicy.class);
        storage = mock(ConversationMediaStorage.class);
        conversations = mock(ConversationService.class);
        service = new InstagramMessageMediaService(jdbc, policy, storage, cipher, conversations, properties, Clock.systemUTC(), transactions);
    }

    @AfterEach void cleanup() {
        jdbc.update("DELETE FROM conversations WHERE id=?", conversation);
        jdbc.update("DELETE FROM seller_integrations WHERE id=?", integration);
        jdbc.update("DELETE FROM sellers WHERE id=?", seller);
    }

    @Test void descriptorsAreEncryptedDurableDeduplicatedAndNeverExposedInHistory() throws Exception {
        String sealed = pending();
        assertThat(sealed).doesNotContain(locator, "synthetic-secret", "lookaside");
        media.attachInbound(seller, conversation, message, sealed);
        assertThat(media.attachments(seller, conversation, message)).hasSize(1);
        var dto = media.enrich(seller, conversation, new ConversationDTOs.ChatMessage(
                message, "CUSTOMER", "Image received", Instant.now(), null, null, null, null, null, null, null, null, null));
        assertThat(dto.mediaRevision()).isEqualTo(1);
        assertThat(mapper.writeValueAsString(dto)).doesNotContain("source_locator", "storage_ref", "locator", "synthetic-secret");
        assertThat(media.attachments(UUID.randomUUID(), conversation, message)).isEmpty();
        verifyNoInteractions(policy, storage);
    }

    @Test void batchEnrichExposesDeliveryUrlOnlyForReadyCatalogMediaAndPreservesTenantIsolation() throws Exception {
        String secondMessage = "mid.synthetic.ai";
        jdbc.update("""
                INSERT INTO conversation_messages(seller_id,conversation_id,integration_id,provider_message_id,role,content,occurred_at)
                VALUES (?,?,?,?,'AI','Voici le produit',now())
                """, seller, conversation, integration, secondMessage);
        pending();
        String privateRef = "private/customer/" + UUID.randomUUID();
        jdbc.update("UPDATE conversation_message_attachments SET status='READY',storage_ref=?,mime_type='image/png',size_bytes=3,source_locator=NULL WHERE id=?",
                privateRef, attachment);

        UUID productId = UUID.randomUUID();
        String catalogUrl = "https://res.cloudinary.com/demo/image/upload/f_jpg,q_auto:good,w_1080,c_limit/smarttijara/products/s1/item.jpg";
        var outbound = new com.smarttijara.product.OutboundProductMedia(
                productId, "image", catalogUrl, "image/jpeg", 45_000L, catalogUrl, null, 0);
        media.attachPrepared(new ConversationMediaRepository.PreparedAttachmentSpec(
                seller, conversation, secondMessage, outbound, "READY"));

        var byMsg = media.attachmentsByMessageIds(seller, conversation, List.of(message, secondMessage));
        assertThat(byMsg).containsKeys(message, secondMessage);
        assertThat(byMsg.get(message).get(0).productId()).isNull();
        assertThat(byMsg.get(message).get(0).deliveryUrl()).isNull();
        assertThat(byMsg.get(secondMessage).get(0).productId()).isEqualTo(productId);
        assertThat(byMsg.get(secondMessage).get(0).deliveryUrl()).isEqualTo(catalogUrl);
        assertThat(media.attachmentsByMessageIds(UUID.randomUUID(), conversation, List.of(message, secondMessage))).isEmpty();

        var input = List.of(
                new ConversationDTOs.ChatMessage(message, "CUSTOMER", "Image", Instant.now(), null, null, null, null, null, null, null, null, null),
                new ConversationDTOs.ChatMessage(secondMessage, "AI", "Voici le produit", Instant.now(), null, null, null, null, null, null, null, null, null));
        var enriched = media.enrichAll(seller, conversation, input);
        assertThat(enriched).hasSize(2);
        assertThat(enriched.get(0).attachments().get(0).deliveryUrl()).isNull();
        assertThat(enriched.get(1).attachments().get(0).deliveryUrl()).isEqualTo(catalogUrl);
        String json = mapper.writeValueAsString(enriched);
        assertThat(json).doesNotContain(privateRef, "source_locator", "storage_ref");
    }

    @Test void unsupportedDescriptorsDoNotDownloadOrRetainTheirLocator() {
        String sealed = media.seal(List.of(new InstagramMessageAttachment.Descriptor(attachment, 0, "video", null, locator)));
        media.attachInbound(seller, conversation, message, sealed);
        assertThat(state()).isEqualTo("UNSUPPORTED");
        assertThat(jdbc.queryForObject("SELECT source_locator FROM conversation_message_attachments WHERE id=?", String.class, attachment)).isNull();
        assertThat(service.claim()).isNull();
        verifyNoInteractions(policy, storage);
    }

    @Test void downloadAndUploadRunOutsideSqlTransactionThenReadySurvivesReload() {
        pending();
        when(policy.download(locator, true)).thenAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return new InstagramMediaUrlPolicy.Media(new byte[]{1, 2, 3}, "image/png", "png");
        });
        when(storage.store(any(), any(), eq("image/png"))).thenAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return "private/synthetic";
        });
        var job = service.claim();
        assertThat(state()).isEqualTo("PROCESSING");
        assertThat(service.claim()).isNull();
        service.resolve(job);
        assertThat(state()).isEqualTo("READY");
        var reloaded = media.attachments(seller, conversation, message).get(0);
        assertThat(reloaded.revision()).isEqualTo(3);
        assertThat(reloaded.sizeBytes()).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT source_locator FROM conversation_message_attachments WHERE id=?", String.class, attachment)).isNull();
        verify(storage).store(eq(job.owner()), any(), eq("image/png"));
        verify(conversations, times(2)).publishProviderMediaUpdate(seller, conversation, message);
    }

    @Test void expiredLeaseCannotOverwriteNewOwnerAndItsUploadIsDeleted() {
        pending();
        var stale = service.claim();
        jdbc.update("UPDATE conversation_message_attachments SET lease_until=now()-interval '1 second' WHERE id=?", attachment);
        var active = service.claim();
        assertThat(active.owner()).isNotEqualTo(stale.owner());
        when(policy.download(locator, true)).thenReturn(new InstagramMediaUrlPolicy.Media(new byte[]{1}, "image/png", "png"));
        when(storage.store(eq(stale.owner()), any(), anyString())).thenReturn("private/stale");
        service.resolve(stale);
        assertThat(state()).isEqualTo("PROCESSING");
        verify(storage).delete("private/stale");
        assertThat(jdbc.queryForObject("SELECT lease_owner FROM conversation_message_attachments WHERE id=?", UUID.class, attachment)).isEqualTo(active.owner());
    }

    @Test void retriesAreBoundedAndTerminalFailureClearsEncryptedLocator() {
        pending();
        when(policy.download(locator, true)).thenThrow(new InstagramMediaUrlPolicy.MediaFailure(
                InstagramMediaUrlPolicy.FailureReason.MEDIA_TIMEOUT, true));
        for (int attempt = 1; attempt <= 3; attempt++) {
            jdbc.update("UPDATE conversation_message_attachments SET available_at=now()-interval '1 second' WHERE id=?", attachment);
            service.resolve(service.claim());
            assertThat(state()).isEqualTo(attempt < 3 ? "PENDING" : "FAILED");
        }
        assertThat(service.claim()).isNull();
        assertThat(jdbc.queryForObject("SELECT source_locator FROM conversation_message_attachments WHERE id=?", String.class, attachment)).isNull();
        verifyNoInteractions(storage);
    }

    @Test void expiredProviderUrlIsTerminalExpired() {
        pending();
        when(policy.download(locator, true)).thenThrow(new InstagramMediaUrlPolicy.MediaFailure(
                InstagramMediaUrlPolicy.FailureReason.MEDIA_EXPIRED, false));
        service.resolve(service.claim());
        assertThat(state()).isEqualTo("EXPIRED");
        verifyNoInteractions(storage);
    }

    @Test void accessRequiresParentSellerAndConversationAndCapsValidityAtRetention() {
        ready();
        Instant expiry = Instant.now().plusSeconds(90);
        jdbc.update("UPDATE conversation_message_attachments SET expires_at=? WHERE id=?", java.sql.Timestamp.from(expiry), attachment);
        when(storage.read(eq("private/synthetic"), eq("image/png"), any())).thenReturn("https://api.cloudinary.com/signed-synthetic");
        var access = service.access(seller, conversation, attachment);
        assertThat(access.expiresAt()).isCloseTo(expiry, within(1, java.time.temporal.ChronoUnit.MICROS));
        assertThat(access.url()).doesNotContain("lookaside", "synthetic-secret");
        assertThatThrownBy(() -> service.access(UUID.randomUUID(), conversation, attachment)).isInstanceOfSatisfying(
                ResponseStatusException.class, failure -> assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
        assertThatThrownBy(() -> service.access(seller, UUID.randomUUID(), attachment)).isInstanceOfSatisfying(
                ResponseStatusException.class, failure -> assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
        verify(storage, times(1)).read(anyString(), anyString(), any());
    }

    @Test void retentionRemovesPrivateAssetAndPublishesWithoutChangingChronology() {
        ready();
        Instant activity = jdbc.queryForObject("SELECT last_activity FROM conversations WHERE id=?", java.sql.Timestamp.class, conversation).toInstant();
        jdbc.update("UPDATE conversation_message_attachments SET expires_at=now()-interval '1 second' WHERE id=?", attachment);
        service.poll();
        assertThat(state()).isEqualTo("EXPIRED");
        verify(storage).delete("private/synthetic");
        verify(conversations).publishProviderMediaUpdate(seller, conversation, message);
        assertThat(jdbc.queryForObject("SELECT last_activity FROM conversations WHERE id=?", java.sql.Timestamp.class, conversation).toInstant()).isEqualTo(activity);
        assertThatThrownBy(() -> service.access(seller, conversation, attachment)).isInstanceOfSatisfying(
                ResponseStatusException.class, failure -> assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.GONE));
    }

    @Test void deletingConversationDurablyQueuesPrivateMediaButNeverCatalogImages() {
        pending();
        String privateReference = "private/deleted/" + UUID.randomUUID();
        String catalogReference = "https://res.cloudinary.com/synthetic/catalog-" + UUID.randomUUID() + ".png";
        jdbc.update("""
                UPDATE conversation_message_attachments SET status='READY',storage_ref=?,mime_type='image/png',
                    size_bytes=3,source_locator=NULL WHERE id=?
                """, privateReference, attachment);
        jdbc.update("""
                INSERT INTO conversation_message_attachments(id,message_id,position,provider_type,media_type,status,
                    storage_ref,mime_type,size_bytes,product_id)
                SELECT ?,id,1,'image','image','READY',?,'image/png',3,? FROM conversation_messages
                WHERE seller_id=? AND conversation_id=? AND provider_message_id=?
                """, UUID.randomUUID(), catalogReference, UUID.randomUUID(), seller, conversation, message);
        jdbc.update("DELETE FROM conversations WHERE id=?", conversation);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM conversation_media_deletions WHERE storage_ref=?",
                Integer.class, privateReference)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM conversation_media_deletions WHERE storage_ref=?",
                Integer.class, catalogReference)).isZero();
        doAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return null;
        }).when(storage).delete(privateReference);
        service.poll();
        verify(storage).delete(privateReference);
        verify(storage, never()).delete(catalogReference);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM conversation_media_deletions WHERE storage_ref=?",
                Integer.class, privateReference)).isZero();
    }

    @Test void deletionFailuresRemainDurableAndAreRetriedAfterTheirDelay() {
        String reference = "private/retry-delete/" + UUID.randomUUID();
        jdbc.update("INSERT INTO conversation_media_deletions(storage_ref) VALUES (?)", reference);
        doThrow(new IllegalStateException("synthetic storage unavailable")).doNothing().when(storage).delete(reference);
        service.poll();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM conversation_media_deletions WHERE storage_ref=?",
                Integer.class, reference)).isEqualTo(1);
        service.poll();
        verify(storage, times(1)).delete(reference);
        jdbc.update("UPDATE conversation_media_deletions SET available_at=now()-interval '1 second' WHERE storage_ref=?", reference);
        service.poll();
        verify(storage, times(2)).delete(reference);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM conversation_media_deletions WHERE storage_ref=?",
                Integer.class, reference)).isZero();
    }

    @Test void rolledBackCompletionPreservesKnownUploadForDelayedCleanup() {
        pending();
        var job = service.claim();
        String reference = "private/completion-failed/" + UUID.randomUUID();
        when(policy.download(locator, true)).thenReturn(new InstagramMediaUrlPolicy.Media(new byte[]{1}, "image/png", "png"));
        when(storage.store(eq(job.owner()), any(), anyString())).thenReturn(reference);
        doThrow(new IllegalStateException("synthetic completion failure")).doNothing().when(conversations)
                .publishProviderMediaUpdate(seller, conversation, message);
        service.resolve(job);
        assertThat(state()).isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("""
                SELECT available_at>now()+interval '2 minutes' FROM conversation_media_deletions WHERE storage_ref=?
                """, Boolean.class, reference)).isTrue();
        service.poll();
        verify(storage, never()).delete(reference);
        jdbc.update("UPDATE conversation_media_deletions SET available_at=now()-interval '1 second' WHERE storage_ref=?", reference);
        service.poll();
        verify(storage).delete(reference);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM conversation_media_deletions WHERE storage_ref=?",
                Integer.class, reference)).isZero();
    }

    @Test void cleanupNeverDeletesAReferenceStillOwnedByAnAttachment() {
        ready();
        String reference = "private/still-owned/" + UUID.randomUUID();
        jdbc.update("UPDATE conversation_message_attachments SET storage_ref=? WHERE id=?", reference, attachment);
        jdbc.update("INSERT INTO conversation_media_deletions(storage_ref) VALUES (?)", reference);
        service.poll();
        verify(storage, never()).delete(reference);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM conversation_media_deletions WHERE storage_ref=?",
                Integer.class, reference)).isEqualTo(1);
        jdbc.update("DELETE FROM conversation_messages WHERE seller_id=? AND conversation_id=? AND provider_message_id=?",
                seller, conversation, message);
        service.poll();
        verify(storage).delete(reference);
    }

    private String pending() {
        String sealed = media.seal(List.of(new InstagramMessageAttachment.Descriptor(attachment, 0, "image", "image", locator)));
        media.attachInbound(seller, conversation, message, sealed);
        return sealed;
    }

    private void ready() {
        pending();
        jdbc.update("UPDATE conversation_message_attachments SET status='READY',storage_ref='private/synthetic',mime_type='image/png',size_bytes=3,source_locator=NULL WHERE id=?", attachment);
    }

    private String state() {
        return jdbc.queryForObject("SELECT status FROM conversation_message_attachments WHERE id=?", String.class, attachment);
    }
}
