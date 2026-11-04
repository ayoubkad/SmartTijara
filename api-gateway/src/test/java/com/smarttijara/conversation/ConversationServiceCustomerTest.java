package com.smarttijara.conversation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.auth.SellerRepository;
import com.smarttijara.common.PhoneNormalizer;
import com.smarttijara.instagram.InstagramMessageAttachment;
import com.smarttijara.webhook.EvolutionApiService;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.core.ListOperations;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

@ExtendWith(MockitoExtension.class)
class ConversationServiceCustomerTest {

    @Mock
    private ConversationRepository conversationRepository;
    @Mock
    private SellerRepository sellerRepository;
    @Mock
    private StringRedisTemplate redisTemplate;
    @Mock
    private EvolutionApiService evolutionApiService;
    @Mock
    private ListOperations<String, String> listOperations;
    @SuppressWarnings("rawtypes")
    @Mock
    private StreamOperations streamOperations;

    private ConversationService conversationService;
    private ObjectMapper objectMapper;

    private final UUID sellerId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());
        conversationService = new ConversationService(
                conversationRepository,
                sellerRepository,
                redisTemplate,
                evolutionApiService,
                objectMapper
        );
    }

    @AfterEach
    void clearTransactionSynchronization() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    @Test
    void phoneNormalizerStripsWhitespaceAndNonDigits() {
        // Space-separated Moroccan formats
        assertThat(PhoneNormalizer.normalizeMoroccan("06 58 95 70 78")).isEqualTo("212658957078");
        assertThat(PhoneNormalizer.normalizeMoroccan("+212 658-957078")).isEqualTo("212658957078");
        assertThat(PhoneNormalizer.normalizeMoroccan("06-58-95-70-78")).isEqualTo("212658957078");
        assertThat(PhoneNormalizer.normalizeMoroccan(" 0658957078 ")).isEqualTo("212658957078");
        // Non-Moroccan or already normalized
        assertThat(PhoneNormalizer.normalizeMoroccan("212658957078")).isEqualTo("212658957078");
        assertThat(PhoneNormalizer.normalizeMoroccan("658957078")).isEqualTo("212658957078");
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void degradedClassificationSurvivesExistingRedisHistorySseAndDashboardReload() throws Exception {
        UUID conversationId = UUID.randomUUID();
        var metadata = AiReplyMetadata.from("DEGRADED", "QUOTA_OR_RATE_LIMIT");
        when(redisTemplate.execute(any(RedisScript.class), anyList(), anyString(), anyString(), anyString())).thenReturn(1L);
        when(redisTemplate.opsForStream()).thenReturn(streamOperations);
        when(streamOperations.add(anyString(), anyMap())).thenReturn(RecordId.of("1-0"));
        conversationService.appendHistory(sellerId, "212600000000", "AI", "Safe fallback", "synthetic-fallback",
                Instant.EPOCH, conversationId, null, metadata);
        var stored = ArgumentCaptor.forClass(String.class);
        verify(redisTemplate).execute(any(RedisScript.class), anyList(), anyString(), anyString(), stored.capture());
        var event = ArgumentCaptor.forClass(Map.class);
        verify(streamOperations).add(anyString(), event.capture());
        var eventMessage = objectMapper.readTree((String) event.getValue().get("data")).path("message");
        assertThat(eventMessage.path("generationOutcome").asText()).isEqualTo("DEGRADED");
        assertThat(eventMessage.path("failureCategory").asText()).isEqualTo("QUOTA_OR_RATE_LIMIT");
        Conversation conversation = new Conversation();
        conversation.setId(conversationId); conversation.setSellerId(sellerId); conversation.setCustomerPhone("212600000000");
        conversation.setStatus("AI_HANDLING");
        when(conversationRepository.findBySellerIdAndId(sellerId, conversationId)).thenReturn(Optional.of(conversation));
        when(redisTemplate.opsForList()).thenReturn(listOperations);
        when(listOperations.size(anyString())).thenReturn(1L);
        when(listOperations.range(anyString(), anyLong(), anyLong())).thenReturn(List.of(stored.getValue()));
        var loaded = conversationService.detail(sellerId, conversationId, null, 20).messages().getFirst();
        assertThat(loaded.generationOutcome()).isEqualTo("DEGRADED");
        assertThat(loaded.failureCategory()).isEqualTo("QUOTA_OR_RATE_LIMIT");
        assertThat(loaded.content()).isEqualTo("Safe fallback");
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void optionalInstagramMediaRepositoryDoesNotChangeWhatsAppHistoryOrSse() throws Exception {
        var media = mock(ConversationMediaRepository.class);
        conversationService.setMedia(media);
        UUID conversationId = UUID.randomUUID();
        when(redisTemplate.execute(any(RedisScript.class), anyList(), anyString(), anyString(), anyString())).thenReturn(1L);
        stubConversationPublish();
        conversationService.appendHistory(sellerId, "212600000000", "AI", "WhatsApp reply", "whatsapp-message",
                Instant.EPOCH, conversationId, null, AiReplyMetadata.LEGACY);
        var event = ArgumentCaptor.forClass(Map.class);
        verify(streamOperations).add(anyString(), event.capture());
        var message = objectMapper.readTree((String) event.getValue().get("data")).path("message");
        assertThat(message.path("id").asText()).isEqualTo("whatsapp-message");
        assertThat(message.path("content").asText()).isEqualTo("WhatsApp reply");
        assertThat(message.has("attachments")).isFalse();
        assertThat(message.has("mediaRevision")).isFalse();
        verifyNoInteractions(media);
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void instagramSseEnrichesTheOwnedMessageWithItsPersistedMediaRevision() throws Exception {
        var media = mock(ConversationMediaRepository.class);
        conversationService.setMedia(media);
        UUID conversationId = UUID.randomUUID();
        UUID attachmentId = UUID.randomUUID();
        Conversation providerConversation = conversation(conversationId, null);
        providerConversation.setChannel("INSTAGRAM");
        providerConversation.setIntegrationId(UUID.randomUUID());
        providerConversation.setProviderExternalId("123456789");
        when(conversationRepository.save(providerConversation)).thenReturn(providerConversation);
        stubConversationPublish();
        when(media.enrich(eq(sellerId), eq(conversationId), any())).thenAnswer(invocation -> {
            ConversationDTOs.ChatMessage original = invocation.getArgument(2);
            return new ConversationDTOs.ChatMessage(original.id(), original.role(), original.content(), original.createdAt(),
                    original.clientSideCorrelationId(), original.deliveryStatus(), original.generationOutcome(), original.failureCategory(),
                    original.sourceKind(), original.sourceSubtype(), original.attachmentCount(),
                    List.of(new InstagramMessageAttachment(attachmentId, 0, "image", "image", "READY", "image/png", 128L, null, 4L, null)), 4L);
        });
        conversationService.publishProviderAiUpdate(providerConversation, "instagram-message", "Catalog image", "SENT",
                Instant.EPOCH, "synthetic-request");
        var events = ArgumentCaptor.forClass(Map.class);
        verify(streamOperations, times(2)).add(anyString(), events.capture());
        Map event = events.getAllValues().stream().filter(value -> "message".equals(value.get("event"))).findFirst().orElseThrow();
        var message = objectMapper.readTree((String) event.get("data")).path("message");
        assertThat(message.path("id").asText()).isEqualTo("instagram-message");
        assertThat(message.path("deliveryStatus").asText()).isEqualTo("SENT");
        assertThat(message.path("createdAt").asLong()).isZero();
        assertThat(message.path("mediaRevision").asLong()).isEqualTo(4L);
        assertThat(message.path("attachments").get(0).path("id").asText()).isEqualTo(attachmentId.toString());
        verify(media).enrich(eq(sellerId), eq(conversationId), argThat(value -> "instagram-message".equals(value.id())));
    }

    @Test
    void createCustomerAllowsNullOrEmptyName() {
        String phone = "0658957078";
        String normalizedPhone = "212658957078";
        stubConversationPublish();

        when(conversationRepository.findBySellerIdAndCustomerPhone(sellerId, normalizedPhone))
                .thenReturn(Optional.empty());
        when(sellerRepository.existsById(sellerId)).thenReturn(true);

        Conversation savedEntity = new Conversation();
        savedEntity.setSellerId(sellerId);
        savedEntity.setCustomerPhone(normalizedPhone);
        savedEntity.setStatus("AI_HANDLING");
        savedEntity.setPriorityScore(0);
        // It should save successfully

        when(conversationRepository.save(any(Conversation.class))).thenAnswer(invocation -> {
            Conversation c = invocation.getArgument(0);
            assertThat(c.getCustomerName()).isNull();
            return c;
        });

        ConversationDTOs.ConversationSummary summary = conversationService.createCustomer(sellerId, null, phone);

        assertThat(summary.customerPhone()).isEqualTo(normalizedPhone);
        assertThat(summary.customerName()).isNull();
        verify(conversationRepository).save(any(Conversation.class));
        verify(redisTemplate).delete("smarttijara:dashboard:overview:v6:" + sellerId);
    }

    @Test
    void createCustomerThrows404WhenSellerWasDeleted() {
        // Simulates the FK violation scenario: seller was deleted by abandoned account cleanup,
        // but the AI service still tries to create a conversation for this seller.
        when(conversationRepository.findBySellerIdAndCustomerPhone(sellerId, "212658957078"))
                .thenReturn(Optional.empty());
        when(sellerRepository.existsById(sellerId)).thenReturn(false);

        assertThatThrownBy(() -> conversationService.createCustomer(sellerId, null, "0658957078"))
                .isInstanceOf(SellerDeletedException.class)
                .hasMessageContaining("Seller")
                .hasMessageContaining("not found");

        // No save should be attempted
        verify(conversationRepository, never()).save(any(Conversation.class));
    }

    @Test
    void listCustomersPagingDelegatesToRepository() {
        Conversation conversation = new Conversation();
        conversation.setSellerId(sellerId);
        conversation.setCustomerPhone("212658957078");

        Page<Conversation> page = new PageImpl<>(List.of(conversation));
        when(conversationRepository.findBySellerIdOrderByLastActivityDesc(eq(sellerId), any(PageRequest.class)))
                .thenReturn(page);

        Page<ConversationDTOs.ConversationSummary> result = conversationService.listCustomers(sellerId, 0, 10);

        assertThat(result.getContent()).hasSize(1);
        assertThat(result.getContent().get(0).customerPhone()).isEqualTo("212658957078");
    }

    @Test
    void getCustomerReturnsNotFoundWhenMissing() {
        UUID customerId = UUID.randomUUID();
        when(conversationRepository.findBySellerIdAndId(sellerId, customerId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> conversationService.getCustomer(sellerId, customerId))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Customer not found.");
    }

    @Test
    void updateCustomerModifiesFields() {
        UUID customerId = UUID.randomUUID();
        stubConversationPublish();
        Conversation existing = new Conversation();
        existing.setId(customerId);
        existing.setSellerId(sellerId);
        existing.setCustomerPhone("212658957078");
        existing.setCustomerName("Old Name");

        when(conversationRepository.findBySellerIdAndId(sellerId, customerId)).thenReturn(Optional.of(existing));
        when(conversationRepository.save(any(Conversation.class))).thenAnswer(inv -> inv.getArgument(0));

        ConversationDTOs.ConversationSummary result = conversationService.updateCustomer(sellerId, customerId, "New Name", "0611111111");

        assertThat(result.customerName()).isEqualTo("New Name");
        assertThat(result.customerPhone()).isEqualTo("212611111111");
        verify(conversationRepository).save(existing);
    }

    @Test
    void updateCustomerThrowsWhenPhoneAlreadyInUse() {
        UUID customerId = UUID.randomUUID();
        Conversation existing = new Conversation();
        existing.setId(customerId);
        existing.setSellerId(sellerId);
        existing.setCustomerPhone("212658957078");

        UUID otherCustomerId = UUID.randomUUID();
        Conversation other = new Conversation();
        other.setId(otherCustomerId);
        other.setSellerId(sellerId);
        other.setCustomerPhone("212611111111");

        when(conversationRepository.findBySellerIdAndId(sellerId, customerId)).thenReturn(Optional.of(existing));
        when(conversationRepository.findBySellerIdAndCustomerPhone(sellerId, "212611111111")).thenReturn(Optional.of(other));

        assertThatThrownBy(() -> conversationService.updateCustomer(sellerId, customerId, "Some Name", "0611111111"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Phone number already in use by another customer.");

        verify(conversationRepository, never()).save(any(Conversation.class));
    }

    @Test
    void resolveMarksConversationResolvedAndInvalidatesDashboardCache() {
        UUID conversationId = UUID.randomUUID();
        stubConversationPublish();
        when(redisTemplate.execute(any(RedisScript.class), anyList())).thenReturn(1L);
        Conversation existing = conversation(conversationId, "212658957078");
        existing.setStatus(MessageClassifier.HOT_LEAD);
        existing.setPriorityScore(20);
        existing.setPreviousStatus(MessageClassifier.REQUIRES_ATTENTION);

        when(conversationRepository.lockBySellerIdAndId(sellerId, conversationId))
                .thenReturn(Optional.of(existing));
        when(conversationRepository.save(any(Conversation.class))).thenAnswer(invocation -> invocation.getArgument(0));

        ConversationDTOs.ConversationSummary result = conversationService.resolve(sellerId, conversationId);

        assertThat(result.status()).isEqualTo(MessageClassifier.RESOLVED);
        assertThat(result.priorityScore()).isZero();
        assertThat(existing.getPreviousStatus()).isNull();
        assertThat(existing.getLastActivity()).isNotNull();
        verify(conversationRepository).save(existing);
        verify(redisTemplate).delete("smarttijara:dashboard:overview:v6:" + sellerId);
    }

    @Test
    void upsertReopensResolvedConversationWhenCustomerSendsNewMessage() {
        UUID conversationId = UUID.randomUUID();
        stubConversationPublish();
        Conversation existing = conversation(conversationId, "212658957078");
        existing.setStatus(MessageClassifier.RESOLVED);
        existing.setPriorityScore(0);

        when(conversationRepository.findOwnedWhatsAppIdByPhone(sellerId, "212658957078"))
                .thenReturn(Optional.of(conversationId));
        when(conversationRepository.lockBySellerIdAndId(sellerId, conversationId)).thenReturn(Optional.of(existing));
        when(conversationRepository.save(any(Conversation.class))).thenAnswer(invocation -> invocation.getArgument(0));

        ConversationDTOs.ConversationSummary result = conversationService.upsert(
                sellerId,
                "0658957078",
                "Fatima",
                "wach kayn had produit?",
                "CUSTOMER",
                MessageClassifier.HOT_LEAD,
                MessageClassifier.priorityDelta(MessageClassifier.HOT_LEAD),
                false,
                "wa-new-message",
                Instant.parse("2026-06-24T10:00:00Z")
        );

        assertThat(result.status()).isEqualTo(MessageClassifier.HOT_LEAD);
        assertThat(result.priorityScore()).isEqualTo(20);
        assertThat(result.lastMessageRole()).isEqualTo("CUSTOMER");
        assertThat(result.lastMessageId()).isEqualTo("wa-new-message");
        verify(conversationRepository).save(existing);
        verify(redisTemplate).delete("smarttijara:dashboard:overview:v6:" + sellerId);
    }

    @Test
    void upsertPreservesHotLeadStatusWhenNewMessageIsAiHandling() {
        UUID conversationId = UUID.randomUUID();
        stubConversationPublish();
        Conversation existing = conversation(conversationId, "212658957078");
        existing.setStatus(MessageClassifier.HOT_LEAD);
        existing.setPriorityScore(20);

        when(conversationRepository.findOwnedWhatsAppIdByPhone(sellerId, "212658957078"))
                .thenReturn(Optional.of(conversationId));
        when(conversationRepository.lockBySellerIdAndId(sellerId, conversationId)).thenReturn(Optional.of(existing));
        when(conversationRepository.save(any(Conversation.class))).thenAnswer(invocation -> invocation.getArgument(0));

        ConversationDTOs.ConversationSummary result = conversationService.upsert(
                sellerId,
                "0658957078",
                "Fatima",
                "ok merci",
                "CUSTOMER",
                MessageClassifier.AI_HANDLING,
                MessageClassifier.priorityDelta(MessageClassifier.AI_HANDLING),
                false,
                "wa-normal-message",
                Instant.parse("2026-06-24T10:05:00Z")
        );

        assertThat(result.status()).isEqualTo(MessageClassifier.HOT_LEAD);
        assertThat(existing.getStatus()).isEqualTo(MessageClassifier.HOT_LEAD);
        verify(conversationRepository).save(existing);
    }

    @Test
    void reopenIfResolvedUpdatesStatusAndPublishes() {
        UUID conversationId = UUID.randomUUID();
        stubConversationPublish();
        Conversation existing = conversation(conversationId, "212658957078");
        existing.setStatus(MessageClassifier.RESOLVED);
        existing.setPriorityScore(0);

        when(conversationRepository.findBySellerIdAndCustomerPhone(sellerId, "212658957078"))
                .thenReturn(Optional.of(existing));
        when(conversationRepository.save(any(Conversation.class))).thenAnswer(invocation -> invocation.getArgument(0));

        conversationService.reopenIfResolved(
                sellerId,
                "0658957078",
                MessageClassifier.HOT_LEAD,
                "wach kayn had produit?",
                "wa-reopen-msg"
        );

        assertThat(existing.getStatus()).isEqualTo(MessageClassifier.HOT_LEAD);
        assertThat(existing.getPriorityScore()).isEqualTo(20);
        assertThat(existing.getLastMessage()).isEqualTo("wach kayn had produit?");
        assertThat(existing.getLastMessageRole()).isEqualTo("CUSTOMER");
        assertThat(existing.getLastMessageId()).isEqualTo("wa-reopen-msg");
        assertThat(existing.getPreviousStatus()).isNull();
        verify(conversationRepository).save(existing);
        verify(redisTemplate).delete("smarttijara:dashboard:overview:v6:" + sellerId);
    }

    @Test
    void reopenIfResolvedDoesNothingIfConversationNotResolved() {
        UUID conversationId = UUID.randomUUID();
        Conversation existing = conversation(conversationId, "212658957078");
        existing.setStatus(MessageClassifier.AI_HANDLING);
        existing.setPriorityScore(5);

        when(conversationRepository.findBySellerIdAndCustomerPhone(sellerId, "212658957078"))
                .thenReturn(Optional.of(existing));

        conversationService.reopenIfResolved(
                sellerId,
                "0658957078",
                MessageClassifier.HOT_LEAD,
                "wach kayn had produit?",
                "wa-reopen-msg"
        );

        assertThat(existing.getStatus()).isEqualTo(MessageClassifier.AI_HANDLING);
        assertThat(existing.getPriorityScore()).isEqualTo(5);
        verify(conversationRepository, never()).save(any(Conversation.class));
    }

    @Test
    void deleteCustomerRemovesEntityAndRedisHistory() {
        UUID customerId = UUID.randomUUID();
        Conversation existing = new Conversation();
        existing.setId(customerId);
        existing.setSellerId(sellerId);
        existing.setCustomerPhone("212658957078");

        when(conversationRepository.findBySellerIdAndId(sellerId, customerId)).thenReturn(Optional.of(existing));

        conversationService.deleteCustomer(sellerId, customerId);

        verify(conversationRepository).delete(existing);
        verify(redisTemplate).delete(startsWith("session:")); // historyKey cleanup
        verify(redisTemplate).delete("smarttijara:dashboard:overview:v6:" + sellerId);
    }

    @Test
    void detailKeepsIdenticalTextWhenMessageIdsDiffer() throws Exception {
        UUID conversationId = UUID.randomUUID();
        Conversation conversation = conversation(conversationId, "212658957078");

        when(conversationRepository.findBySellerIdAndId(sellerId, conversationId))
                .thenReturn(Optional.of(conversation));
        when(redisTemplate.opsForList()).thenReturn(listOperations);
        when(listOperations.size(anyString())).thenReturn(2L);
        when(listOperations.range(anyString(), eq(0L), eq(1L))).thenReturn(List.of(
                messagePayload("wa-1", "CUSTOMER", "ok", "2026-05-28T10:00:00Z"),
                messagePayload("wa-2", "CUSTOMER", "ok", "2026-05-28T10:00:00Z")
        ));

        ConversationDTOs.ConversationDetail detail = conversationService.detail(sellerId, conversationId, null, 20);

        assertThat(detail.messages()).extracting(ConversationDTOs.ChatMessage::id)
                .containsExactly("wa-1", "wa-2");
        assertThat(detail.messages()).extracting(ConversationDTOs.ChatMessage::content)
                .containsExactly("ok", "ok");
    }

    @Test
    void detailDropsOnlyRepeatedMessageId() throws Exception {
        UUID conversationId = UUID.randomUUID();
        Conversation conversation = conversation(conversationId, "212658957078");

        when(conversationRepository.findBySellerIdAndId(sellerId, conversationId))
                .thenReturn(Optional.of(conversation));
        when(redisTemplate.opsForList()).thenReturn(listOperations);
        when(listOperations.size(anyString())).thenReturn(2L);
        when(listOperations.range(anyString(), eq(0L), eq(1L))).thenReturn(List.of(
                messagePayload("wa-1", "CUSTOMER", "ok", "2026-05-28T10:00:00Z"),
                messagePayload("wa-1", "CUSTOMER", "safi", "2026-05-28T10:00:01Z")
        ));

        ConversationDTOs.ConversationDetail detail = conversationService.detail(sellerId, conversationId, null, 20);

        assertThat(detail.messages()).hasSize(1);
        assertThat(detail.messages().getFirst().id()).isEqualTo("wa-1");
        assertThat(detail.messages().getFirst().content()).isEqualTo("ok");
    }

    @Test
    void appendHistoryCommitsIdenticalContentWhenMessageIdsDiffer() {
        when(redisTemplate.execute(any(RedisScript.class), anyList(), anyString(), anyString(), anyString())).thenReturn(1L);
        when(conversationRepository.findBySellerIdAndCustomerPhone(sellerId, "212658957078"))
                .thenReturn(Optional.empty());

        conversationService.appendHistory(sellerId, "212658957078", "CUSTOMER", "ok", "wa-1", Instant.parse("2026-05-28T10:00:00Z"));
        conversationService.appendHistory(sellerId, "212658957078", "CUSTOMER", "ok", "wa-2", Instant.parse("2026-05-28T10:00:01Z"));

        ArgumentCaptor<String> payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(redisTemplate, times(2)).execute(
                any(RedisScript.class),
                anyList(),
                eq("3600000"),
                eq("2592000000"),
                payloadCaptor.capture()
        );
        assertThat(payloadCaptor.getAllValues()).hasSize(2);
        assertThat(payloadCaptor.getAllValues().get(0)).contains("\"messageId\":\"wa-1\"");
        assertThat(payloadCaptor.getAllValues().get(1)).contains("\"messageId\":\"wa-2\"");
    }

    @Test
    void appendHistoryDropsDuplicateMessageIdBeforeCacheWrite() {
        when(redisTemplate.execute(any(RedisScript.class), anyList(), anyString(), anyString(), anyString())).thenReturn(0L);

        String result = conversationService.appendHistory(
                sellerId,
                "212658957078",
                "CUSTOMER",
                "ok",
                "wa-1",
                Instant.parse("2026-05-28T10:00:00Z")
        );

        assertThat(result).isEqualTo("wa-1");
        verify(redisTemplate).execute(any(RedisScript.class), anyList(), eq("3600000"), eq("2592000000"), anyString());
        verify(redisTemplate, never()).opsForStream();
        verify(conversationRepository, never()).findBySellerIdAndCustomerPhone(any(), anyString());
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void appendHistoryPublishesMessageOnlyAfterTransactionCommit() {
        Conversation conversation = conversation(UUID.randomUUID(), "212658957078");
        when(redisTemplate.execute(any(RedisScript.class), anyList(), anyString(), anyString(), anyString())).thenReturn(1L);
        when(redisTemplate.opsForStream()).thenReturn(streamOperations);
        when(streamOperations.add(anyString(), anyMap())).thenReturn(RecordId.of("1-0"));
        when(conversationRepository.findBySellerIdAndCustomerPhone(sellerId, "212658957078"))
                .thenReturn(Optional.of(conversation));

        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);

        conversationService.appendHistory(
                sellerId,
                "212658957078",
                "CUSTOMER",
                "ok",
                "wa-1",
                Instant.parse("2026-05-28T10:00:00Z")
        );

        verify(streamOperations, never()).add(anyString(), anyMap());
        verify(redisTemplate, never()).convertAndSend(anyString(), anyString());

        for (TransactionSynchronization synchronization : TransactionSynchronizationManager.getSynchronizations()) {
            synchronization.afterCommit();
        }

        verify(streamOperations).add(anyString(), anyMap());
        verify(streamOperations).trim(anyString(), eq(1_000L), eq(true));
        verify(redisTemplate).convertAndSend(anyString(), anyString());
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void appendHistoryUsesProvidedConversationIdWithoutRepositoryLookup() {
        UUID conversationId = UUID.randomUUID();
        when(redisTemplate.execute(any(RedisScript.class), anyList(), anyString(), anyString(), anyString())).thenReturn(1L);
        when(redisTemplate.opsForStream()).thenReturn(streamOperations);
        when(streamOperations.add(anyString(), anyMap())).thenReturn(RecordId.of("1-0"));

        conversationService.appendHistory(
                sellerId,
                "212658957078",
                "CUSTOMER",
                "ok",
                "wa-1",
                Instant.parse("2026-05-28T10:00:00Z"),
                conversationId
        );

        ArgumentCaptor<Map> eventCaptor = ArgumentCaptor.forClass(Map.class);
        verify(streamOperations).add(anyString(), eventCaptor.capture());
        assertThat((String) eventCaptor.getValue().get("data")).contains(conversationId.toString());
        verify(conversationRepository, never()).findBySellerIdAndCustomerPhone(any(), anyString());
    }

    @Test
    void detailNormalizesPhoneWhenReadingHistory() throws Exception {
        UUID conversationId = UUID.randomUUID();
        Conversation conversation = conversation(conversationId, "+212 658-957078");
        when(conversationRepository.findBySellerIdAndId(sellerId, conversationId)).thenReturn(Optional.of(conversation));
        when(redisTemplate.opsForList()).thenReturn(listOperations);
        when(listOperations.size(anyString())).thenReturn(1L);
        when(listOperations.range(anyString(), eq(0L), eq(0L))).thenReturn(List.of(
                messagePayload("msg-1", "user", "Salam, bghit commander", "2026-08-20T10:00:00Z")
        ));

        ConversationDTOs.ConversationDetail detail = conversationService.detail(sellerId, conversationId, null, 20);

        assertThat(detail.messages()).hasSize(1);
        assertThat(detail.messages().get(0).role()).isEqualTo("CUSTOMER");
        assertThat(detail.messages().get(0).content()).isEqualTo("Salam, bghit commander");
        assertThat(detail.messages().get(0).id()).isEqualTo("msg-1");
    }

    @Test
    void detailFallsBackToLastMessageWhenRedisHistoryIsEmpty() {
        UUID conversationId = UUID.randomUUID();
        Conversation conversation = conversation(conversationId, "212658957078");
        conversation.setLastMessage("Kayn disponibility?");
        conversation.setLastMessageRole("CUSTOMER");
        conversation.setLastMessageId("msg-last-1");
        conversation.setLastActivity(Instant.parse("2026-08-20T12:00:00Z"));

        when(conversationRepository.findBySellerIdAndId(sellerId, conversationId)).thenReturn(Optional.of(conversation));
        when(redisTemplate.opsForList()).thenReturn(listOperations);
        when(listOperations.size(anyString())).thenReturn(0L);

        ConversationDTOs.ConversationDetail detail = conversationService.detail(sellerId, conversationId, null, 20);

        assertThat(detail.messages()).hasSize(1);
        assertThat(detail.messages().get(0).role()).isEqualTo("CUSTOMER");
        assertThat(detail.messages().get(0).content()).isEqualTo("Kayn disponibility?");
        assertThat(detail.messages().get(0).id()).isEqualTo("msg-last-1");
    }

    private Conversation conversation(UUID conversationId, String phone) {
        Conversation conversation = new Conversation();
        conversation.setId(conversationId);
        conversation.setSellerId(sellerId);
        conversation.setCustomerPhone(phone);
        conversation.setStatus(MessageClassifier.AI_HANDLING);
        conversation.setPriorityScore(0);
        return conversation;
    }

    private String messagePayload(String id, String role, String content, String createdAt) throws Exception {
        return objectMapper.writeValueAsString(java.util.Map.of(
                "id", id,
                "messageId", id,
                "role", role,
                "content", content,
                "createdAt", createdAt
        ));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private void stubConversationPublish() {
        when(redisTemplate.opsForStream()).thenReturn(streamOperations);
        when(streamOperations.add(anyString(), anyMap())).thenReturn(RecordId.of("1-0"));
    }
}
