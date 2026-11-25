package com.smarttijara.conversation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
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
import org.junit.jupiter.api.Nested;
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

    private static final String DEFAULT_PHONE = "212658957078";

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

    private record ExpectedMessage(String id, String role, String content) {}

    private record UpsertSpec(String text, String status, String messageId, Instant timestamp) {}

    private record MessagePayloadSpec(String id, String role, String content, String createdAt) {}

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

    @Nested
    class PhoneNormalizationTests {

        @Test
        void phoneNormalizerStripsWhitespaceAndNonDigits() {
            List<String> rawPhones = List.of(
                    "06 58 95 70 78",
                    "+212 658-957078",
                    "06-58-95-70-78",
                    " 0658957078 ",
                    DEFAULT_PHONE,
                    "658957078"
            );
            assertThat(rawPhones).allSatisfy(raw ->
                    assertThat(PhoneNormalizer.normalizeMoroccan(raw)).isEqualTo(DEFAULT_PHONE));
        }
    }

    @Nested
    class SseAndMediaEnrichmentTests {

        @Test
        @SuppressWarnings({"unchecked", "rawtypes"})
        void degradedClassificationSurvivesExistingRedisHistorySseAndDashboardReload() throws Exception {
            UUID conversationId = UUID.randomUUID();
            var metadata = AiReplyMetadata.from("DEGRADED", "QUOTA_OR_RATE_LIMIT");
            stubHistoryAppendAndPublish();

            conversationService.appendHistory(sellerId, "212600000000", "AI", "Safe fallback", "synthetic-fallback",
                    Instant.EPOCH, conversationId, null, metadata);

            var stored = ArgumentCaptor.forClass(String.class);
            verify(redisTemplate).execute(any(RedisScript.class), anyList(), anyString(), anyString(), stored.capture());
            JsonNode eventMessage = captureSingleStreamMessage();
            assertThat(List.of(
                    eventMessage.path("generationOutcome").asText(),
                    eventMessage.path("failureCategory").asText()))
                    .containsExactly("DEGRADED", "QUOTA_OR_RATE_LIMIT");

            Conversation conversation = conversation(conversationId, "212600000000");
            when(conversationRepository.findBySellerIdAndId(sellerId, conversationId)).thenReturn(Optional.of(conversation));
            when(redisTemplate.opsForList()).thenReturn(listOperations);
            when(listOperations.size(anyString())).thenReturn(1L);
            when(listOperations.range(anyString(), anyLong(), anyLong())).thenReturn(List.of(stored.getValue()));

            var loaded = conversationService.detail(sellerId, conversationId, null, 20).messages().getFirst();
            assertThat(loaded)
                    .extracting(
                            ConversationDTOs.ChatMessage::generationOutcome,
                            ConversationDTOs.ChatMessage::failureCategory,
                            ConversationDTOs.ChatMessage::content)
                    .containsExactly("DEGRADED", "QUOTA_OR_RATE_LIMIT", "Safe fallback");
        }

        @Test
        @SuppressWarnings({"unchecked", "rawtypes"})
        void optionalInstagramMediaRepositoryDoesNotChangeWhatsAppHistoryOrSse() throws Exception {
            var media = mock(ConversationMediaRepository.class);
            conversationService.setMedia(media);
            UUID conversationId = UUID.randomUUID();
            stubHistoryAppendAndPublish();
            when(media.enrich(eq(sellerId), eq(conversationId), any())).thenAnswer(invocation -> invocation.getArgument(2));

            conversationService.appendHistory(sellerId, "212600000000", "AI", "WhatsApp reply", "whatsapp-message",
                    Instant.EPOCH, conversationId, null, AiReplyMetadata.LEGACY);

            JsonNode message = captureSingleStreamMessage();
            assertThat(List.of(
                    message.path("id").asText(),
                    message.path("content").asText(),
                    message.has("attachments"),
                    message.has("mediaRevision")))
                    .containsExactly("whatsapp-message", "WhatsApp reply", false, false);
            verify(media).enrich(eq(sellerId), eq(conversationId), argThat(value -> "whatsapp-message".equals(value.id())));
        }

        @Test
        @SuppressWarnings({"unchecked", "rawtypes"})
        void instagramSseEnrichesTheOwnedMessageWithItsPersistedMediaRevision() throws Exception {
            var media = mock(ConversationMediaRepository.class);
            conversationService.setMedia(media);
            UUID conversationId = UUID.randomUUID();
            UUID attachmentId = UUID.randomUUID();
            Conversation providerConversation = instagramConversation(conversationId);
            when(conversationRepository.save(providerConversation)).thenReturn(providerConversation);
            stubConversationPublish();
            when(media.enrich(eq(sellerId), eq(conversationId), any())).thenAnswer(invocation ->
                    withSingleReadyAttachment(invocation.getArgument(2), attachmentId));

            conversationService.publishProviderAiUpdate(providerConversation, "instagram-message", "Catalog image", "SENT",
                    Instant.EPOCH, "synthetic-request");

            JsonNode message = captureNamedStreamMessage("message", 2);
            assertThat(List.of(
                    message.path("id").asText(),
                    message.path("deliveryStatus").asText(),
                    message.path("createdAt").asLong(),
                    message.path("mediaRevision").asLong(),
                    message.path("attachments").get(0).path("id").asText()))
                    .containsExactly("instagram-message", "SENT", 0L, 4L, attachmentId.toString());
            verify(media).enrich(eq(sellerId), eq(conversationId), argThat(value -> "instagram-message".equals(value.id())));
        }

        private Conversation instagramConversation(UUID conversationId) {
            Conversation providerConversation = conversation(conversationId, null);
            providerConversation.setChannel("INSTAGRAM");
            providerConversation.setIntegrationId(UUID.randomUUID());
            providerConversation.setProviderExternalId("123456789");
            return providerConversation;
        }

        private ConversationDTOs.ChatMessage withSingleReadyAttachment(
                ConversationDTOs.ChatMessage original, UUID attachmentId) {
            return new ConversationDTOs.ChatMessage(
                    original.id(), original.role(), original.content(), original.createdAt(),
                    original.clientSideCorrelationId(), original.deliveryStatus(), original.generationOutcome(),
                    original.failureCategory(), original.sourceKind(), original.sourceSubtype(),
                    original.attachmentCount(),
                    List.of(new InstagramMessageAttachment(
                            attachmentId, 0, "image", "image", "READY", "image/png",
                            128L, null, 4L, null, null, null, null)),
                    4L);
        }

        @SuppressWarnings({"unchecked", "rawtypes"})
        private JsonNode captureSingleStreamMessage() throws Exception {
            var event = ArgumentCaptor.forClass(Map.class);
            verify(streamOperations).add(anyString(), event.capture());
            return objectMapper.readTree((String) event.getValue().get("data")).path("message");
        }

        @SuppressWarnings({"unchecked", "rawtypes"})
        private JsonNode captureNamedStreamMessage(String eventName, int expectedCalls) throws Exception {
            var events = ArgumentCaptor.forClass(Map.class);
            verify(streamOperations, times(expectedCalls)).add(anyString(), events.capture());
            Map<?, ?> event = events.getAllValues().stream()
                    .filter(value -> eventName.equals(value.get("event")))
                    .findFirst()
                    .orElseThrow();
            return objectMapper.readTree((String) event.get("data")).path("message");
        }
    }

    @Nested
    class CustomerCrudTests {

        @Test
        void createCustomerAllowsNullOrEmptyName() {
            stubConversationPublish();
            when(conversationRepository.findBySellerIdAndCustomerPhone(sellerId, DEFAULT_PHONE))
                    .thenReturn(Optional.empty());
            when(sellerRepository.existsById(sellerId)).thenReturn(true);
            when(conversationRepository.save(any(Conversation.class))).thenAnswer(invocation -> {
                Conversation c = invocation.getArgument(0);
                assertThat(c.getCustomerName()).isNull();
                return c;
            });

            ConversationDTOs.ConversationSummary summary = conversationService.createCustomer(sellerId, null, "0658957078");

            assertThat(summary)
                    .extracting(
                            ConversationDTOs.ConversationSummary::customerPhone,
                            ConversationDTOs.ConversationSummary::customerName)
                    .containsExactly(DEFAULT_PHONE, null);
            verify(conversationRepository).save(any(Conversation.class));
            verify(redisTemplate).delete("smarttijara:dashboard:overview:v6:" + sellerId);
        }

        @Test
        void createCustomerThrows404WhenSellerWasDeleted() {
            when(conversationRepository.findBySellerIdAndCustomerPhone(sellerId, DEFAULT_PHONE))
                    .thenReturn(Optional.empty());
            when(sellerRepository.existsById(sellerId)).thenReturn(false);

            assertThatThrownBy(() -> conversationService.createCustomer(sellerId, null, "0658957078"))
                    .isInstanceOf(SellerDeletedException.class)
                    .hasMessageContaining("Seller")
                    .hasMessageContaining("not found");
            verify(conversationRepository, never()).save(any(Conversation.class));
        }

        @Test
        void listCustomersPagingDelegatesToRepository() {
            Conversation conversation = conversation(UUID.randomUUID(), DEFAULT_PHONE);
            Page<Conversation> page = new PageImpl<>(List.of(conversation));
            when(conversationRepository.findBySellerIdOrderByLastActivityDesc(eq(sellerId), any(PageRequest.class)))
                    .thenReturn(page);

            Page<ConversationDTOs.ConversationSummary> result = conversationService.listCustomers(sellerId, 0, 10);

            assertThat(result.getContent())
                    .extracting(ConversationDTOs.ConversationSummary::customerPhone)
                    .containsExactly(DEFAULT_PHONE);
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
            Conversation existing = conversation(customerId, DEFAULT_PHONE);
            existing.setCustomerName("Old Name");

            when(conversationRepository.findBySellerIdAndId(sellerId, customerId)).thenReturn(Optional.of(existing));
            when(conversationRepository.save(any(Conversation.class))).thenAnswer(inv -> inv.getArgument(0));

            ConversationDTOs.ConversationSummary result =
                    conversationService.updateCustomer(sellerId, customerId, "New Name", "0611111111");

            assertThat(result)
                    .extracting(
                            ConversationDTOs.ConversationSummary::customerName,
                            ConversationDTOs.ConversationSummary::customerPhone)
                    .containsExactly("New Name", "212611111111");
            verify(conversationRepository).save(existing);
        }

        @Test
        void updateCustomerThrowsWhenPhoneAlreadyInUse() {
            UUID customerId = UUID.randomUUID();
            Conversation existing = conversation(customerId, DEFAULT_PHONE);
            Conversation other = conversation(UUID.randomUUID(), "212611111111");

            when(conversationRepository.findBySellerIdAndId(sellerId, customerId)).thenReturn(Optional.of(existing));
            when(conversationRepository.findBySellerIdAndCustomerPhone(sellerId, "212611111111"))
                    .thenReturn(Optional.of(other));

            assertThatThrownBy(() -> conversationService.updateCustomer(sellerId, customerId, "Some Name", "0611111111"))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("Phone number already in use by another customer.");
            verify(conversationRepository, never()).save(any(Conversation.class));
        }

        @Test
        void deleteCustomerRemovesEntityAndRedisHistory() {
            UUID customerId = UUID.randomUUID();
            Conversation existing = conversation(customerId, DEFAULT_PHONE);
            when(conversationRepository.findBySellerIdAndId(sellerId, customerId)).thenReturn(Optional.of(existing));

            conversationService.deleteCustomer(sellerId, customerId);

            verify(conversationRepository).delete(existing);
            verify(redisTemplate).delete(startsWith("session:"));
            verify(redisTemplate).delete("smarttijara:dashboard:overview:v6:" + sellerId);
        }
    }

    @Nested
    class LifecycleAndUpsertTests {

        @Test
        @SuppressWarnings("unchecked")
        void resolveMarksConversationResolvedAndInvalidatesDashboardCache() {
            UUID conversationId = UUID.randomUUID();
            stubConversationPublish();
            when(redisTemplate.execute(any(RedisScript.class), anyList())).thenReturn(1L);
            Conversation existing = conversation(conversationId, DEFAULT_PHONE);
            existing.setStatus(MessageClassifier.HOT_LEAD);
            existing.setPriorityScore(20);
            existing.setPreviousStatus(MessageClassifier.REQUIRES_ATTENTION);

            when(conversationRepository.lockBySellerIdAndId(sellerId, conversationId)).thenReturn(Optional.of(existing));
            when(conversationRepository.save(any(Conversation.class))).thenAnswer(invocation -> invocation.getArgument(0));

            ConversationDTOs.ConversationSummary result = conversationService.resolve(sellerId, conversationId);

            assertThat(result)
                    .extracting(
                            ConversationDTOs.ConversationSummary::status,
                            ConversationDTOs.ConversationSummary::priorityScore)
                    .containsExactly(MessageClassifier.RESOLVED, 0);
            assertThat(existing.getPreviousStatus()).isNull();
            assertThat(existing.getLastActivity()).isNotNull();
            verify(conversationRepository).save(existing);
            verify(redisTemplate).delete("smarttijara:dashboard:overview:v6:" + sellerId);
        }

        @Test
        void upsertReopensResolvedConversationWhenCustomerSendsNewMessage() {
            Conversation existing = stubLockedWhatsAppConversation(MessageClassifier.RESOLVED, 0);
            UpsertSpec spec = new UpsertSpec(
                    "wach kayn had produit?", MessageClassifier.HOT_LEAD,
                    "wa-new-message", Instant.parse("2026-06-24T10:00:00Z"));

            ConversationDTOs.ConversationSummary result = upsertCustomerMessage(spec);

            assertThat(result)
                    .extracting(
                            ConversationDTOs.ConversationSummary::status,
                            ConversationDTOs.ConversationSummary::priorityScore,
                            ConversationDTOs.ConversationSummary::lastMessageRole,
                            ConversationDTOs.ConversationSummary::lastMessageId)
                    .containsExactly(MessageClassifier.HOT_LEAD, 20, "CUSTOMER", "wa-new-message");
            verify(conversationRepository).save(existing);
            verify(redisTemplate).delete("smarttijara:dashboard:overview:v6:" + sellerId);
        }

        @Test
        void upsertPreservesHotLeadStatusWhenNewMessageIsAiHandling() {
            Conversation existing = stubLockedWhatsAppConversation(MessageClassifier.HOT_LEAD, 20);
            UpsertSpec spec = new UpsertSpec(
                    "ok merci", MessageClassifier.AI_HANDLING,
                    "wa-normal-message", Instant.parse("2026-06-24T10:05:00Z"));

            ConversationDTOs.ConversationSummary result = upsertCustomerMessage(spec);

            assertThat(List.of(result.status(), existing.getStatus()))
                    .containsExactly(MessageClassifier.HOT_LEAD, MessageClassifier.HOT_LEAD);
            verify(conversationRepository).save(existing);
        }

        @Test
        void reopenIfResolvedUpdatesStatusAndPublishes() {
            stubConversationPublish();
            Conversation existing = conversation(UUID.randomUUID(), DEFAULT_PHONE);
            existing.setStatus(MessageClassifier.RESOLVED);
            existing.setPriorityScore(0);

            when(conversationRepository.findBySellerIdAndCustomerPhone(sellerId, DEFAULT_PHONE))
                    .thenReturn(Optional.of(existing));
            when(conversationRepository.save(any(Conversation.class))).thenAnswer(invocation -> invocation.getArgument(0));

            conversationService.reopenIfResolved(
                    sellerId, "0658957078", MessageClassifier.HOT_LEAD, "wach kayn had produit?", "wa-reopen-msg");

            assertThat(existing)
                    .extracting(
                            Conversation::getStatus,
                            Conversation::getPriorityScore,
                            Conversation::getLastMessage,
                            Conversation::getLastMessageRole,
                            Conversation::getLastMessageId,
                            Conversation::getPreviousStatus)
                    .containsExactly(
                            MessageClassifier.HOT_LEAD, 20, "wach kayn had produit?",
                            "CUSTOMER", "wa-reopen-msg", null);
            verify(conversationRepository).save(existing);
            verify(redisTemplate).delete("smarttijara:dashboard:overview:v6:" + sellerId);
        }

        @Test
        void reopenIfResolvedDoesNothingIfConversationNotResolved() {
            Conversation existing = conversation(UUID.randomUUID(), DEFAULT_PHONE);
            existing.setStatus(MessageClassifier.AI_HANDLING);
            existing.setPriorityScore(5);
            when(conversationRepository.findBySellerIdAndCustomerPhone(sellerId, DEFAULT_PHONE))
                    .thenReturn(Optional.of(existing));

            conversationService.reopenIfResolved(
                    sellerId, "0658957078", MessageClassifier.HOT_LEAD, "wach kayn had produit?", "wa-reopen-msg");

            assertThat(existing)
                    .extracting(Conversation::getStatus, Conversation::getPriorityScore)
                    .containsExactly(MessageClassifier.AI_HANDLING, 5);
            verify(conversationRepository, never()).save(any(Conversation.class));
        }

        private Conversation stubLockedWhatsAppConversation(String status, int priorityScore) {
            UUID conversationId = UUID.randomUUID();
            stubConversationPublish();
            Conversation existing = conversation(conversationId, DEFAULT_PHONE);
            existing.setStatus(status);
            existing.setPriorityScore(priorityScore);
            when(conversationRepository.findOwnedWhatsAppIdByPhone(sellerId, DEFAULT_PHONE))
                    .thenReturn(Optional.of(conversationId));
            when(conversationRepository.lockBySellerIdAndId(sellerId, conversationId))
                    .thenReturn(Optional.of(existing));
            when(conversationRepository.save(any(Conversation.class)))
                    .thenAnswer(invocation -> invocation.getArgument(0));
            return existing;
        }

        private ConversationDTOs.ConversationSummary upsertCustomerMessage(UpsertSpec spec) {
            return conversationService.upsert(
                    sellerId, "0658957078", "Fatima", spec.text(), "CUSTOMER",
                    spec.status(), MessageClassifier.priorityDelta(spec.status()),
                    false, spec.messageId(), spec.timestamp());
        }
    }

    @Nested
    class HistoryAndDetailTests {

        @Test
        void detailKeepsIdenticalTextWhenMessageIdsDiffer() throws Exception {
            ConversationDTOs.ConversationDetail detail = loadDetailWithHistory(DEFAULT_PHONE, List.of(
                    messagePayload(new MessagePayloadSpec("wa-1", "CUSTOMER", "ok", "2026-05-28T10:00:00Z")),
                    messagePayload(new MessagePayloadSpec("wa-2", "CUSTOMER", "ok", "2026-05-28T10:00:00Z"))
            ));

            assertThat(detail.messages()).extracting(ConversationDTOs.ChatMessage::id).containsExactly("wa-1", "wa-2");
            assertThat(detail.messages()).extracting(ConversationDTOs.ChatMessage::content).containsExactly("ok", "ok");
        }

        @Test
        void detailDropsOnlyRepeatedMessageId() throws Exception {
            ConversationDTOs.ConversationDetail detail = loadDetailWithHistory(DEFAULT_PHONE, List.of(
                    messagePayload(new MessagePayloadSpec("wa-1", "CUSTOMER", "ok", "2026-05-28T10:00:00Z")),
                    messagePayload(new MessagePayloadSpec("wa-1", "CUSTOMER", "safi", "2026-05-28T10:00:01Z"))
            ));

            assertSingleMessage(detail, new ExpectedMessage("wa-1", "CUSTOMER", "ok"));
        }

        @Test
        @SuppressWarnings("unchecked")
        void appendHistoryCommitsIdenticalContentWhenMessageIdsDiffer() {
            when(redisTemplate.execute(any(RedisScript.class), anyList(), anyString(), anyString(), anyString()))
                    .thenReturn(1L);
            when(conversationRepository.findBySellerIdAndCustomerPhone(sellerId, DEFAULT_PHONE))
                    .thenReturn(Optional.empty());

            conversationService.appendHistory(
                    sellerId, DEFAULT_PHONE, "CUSTOMER", "ok", "wa-1", Instant.parse("2026-05-28T10:00:00Z"));
            conversationService.appendHistory(
                    sellerId, DEFAULT_PHONE, "CUSTOMER", "ok", "wa-2", Instant.parse("2026-05-28T10:00:01Z"));

            ArgumentCaptor<String> payloadCaptor = ArgumentCaptor.forClass(String.class);
            verify(redisTemplate, times(2)).execute(
                    any(RedisScript.class), anyList(), eq("3600000"), eq("2592000000"), payloadCaptor.capture());
            assertThat(payloadCaptor.getAllValues()).hasSize(2);
            assertThat(payloadCaptor.getAllValues().get(0)).contains("\"messageId\":\"wa-1\"");
            assertThat(payloadCaptor.getAllValues().get(1)).contains("\"messageId\":\"wa-2\"");
        }

        @Test
        @SuppressWarnings("unchecked")
        void appendHistoryDropsDuplicateMessageIdBeforeCacheWrite() {
            when(redisTemplate.execute(any(RedisScript.class), anyList(), anyString(), anyString(), anyString()))
                    .thenReturn(0L);

            String result = conversationService.appendHistory(
                    sellerId, DEFAULT_PHONE, "CUSTOMER", "ok", "wa-1", Instant.parse("2026-05-28T10:00:00Z"));

            assertThat(result).isEqualTo("wa-1");
            verify(redisTemplate).execute(any(RedisScript.class), anyList(), eq("3600000"), eq("2592000000"), anyString());
            verify(redisTemplate, never()).opsForStream();
            verify(conversationRepository, never()).findBySellerIdAndCustomerPhone(any(), anyString());
        }

        @Test
        @SuppressWarnings({"unchecked", "rawtypes"})
        void appendHistoryPublishesMessageOnlyAfterTransactionCommit() {
            Conversation conversation = conversation(UUID.randomUUID(), DEFAULT_PHONE);
            stubHistoryAppendAndPublish();
            when(conversationRepository.findBySellerIdAndCustomerPhone(sellerId, DEFAULT_PHONE))
                    .thenReturn(Optional.of(conversation));

            TransactionSynchronizationManager.initSynchronization();
            TransactionSynchronizationManager.setActualTransactionActive(true);

            conversationService.appendHistory(
                    sellerId, DEFAULT_PHONE, "CUSTOMER", "ok", "wa-1", Instant.parse("2026-05-28T10:00:00Z"));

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
            stubHistoryAppendAndPublish();

            conversationService.appendHistory(
                    sellerId, DEFAULT_PHONE, "CUSTOMER", "ok", "wa-1",
                    Instant.parse("2026-05-28T10:00:00Z"), conversationId);

            ArgumentCaptor<Map> eventCaptor = ArgumentCaptor.forClass(Map.class);
            verify(streamOperations).add(anyString(), eventCaptor.capture());
            assertThat((String) eventCaptor.getValue().get("data")).contains(conversationId.toString());
            verify(conversationRepository, never()).findBySellerIdAndCustomerPhone(any(), anyString());
        }

        @Test
        void detailNormalizesPhoneWhenReadingHistory() throws Exception {
            ConversationDTOs.ConversationDetail detail = loadDetailWithHistory("+212 658-957078", List.of(
                    messagePayload(new MessagePayloadSpec("msg-1", "user", "Salam, bghit commander", "2026-08-20T10:00:00Z"))
            ));

            assertSingleMessage(detail, new ExpectedMessage("msg-1", "CUSTOMER", "Salam, bghit commander"));
        }

        @Test
        void detailFallsBackToLastMessageWhenRedisHistoryIsEmpty() {
            UUID conversationId = UUID.randomUUID();
            Conversation conversation = conversation(conversationId, DEFAULT_PHONE);
            conversation.setLastMessage("Kayn disponibility?");
            conversation.setLastMessageRole("CUSTOMER");
            conversation.setLastMessageId("msg-last-1");
            conversation.setLastActivity(Instant.parse("2026-08-20T12:00:00Z"));

            when(conversationRepository.findBySellerIdAndId(sellerId, conversationId)).thenReturn(Optional.of(conversation));
            when(redisTemplate.opsForList()).thenReturn(listOperations);
            when(listOperations.size(anyString())).thenReturn(0L);

            ConversationDTOs.ConversationDetail detail = conversationService.detail(sellerId, conversationId, null, 20);

            assertSingleMessage(detail, new ExpectedMessage("msg-last-1", "CUSTOMER", "Kayn disponibility?"));
        }

        private ConversationDTOs.ConversationDetail loadDetailWithHistory(String phone, List<String> payloads) {
            UUID conversationId = UUID.randomUUID();
            Conversation conversation = conversation(conversationId, phone);
            when(conversationRepository.findBySellerIdAndId(sellerId, conversationId)).thenReturn(Optional.of(conversation));
            when(redisTemplate.opsForList()).thenReturn(listOperations);
            when(listOperations.size(anyString())).thenReturn((long) payloads.size());
            when(listOperations.range(anyString(), eq(0L), eq((long) payloads.size() - 1))).thenReturn(payloads);
            return conversationService.detail(sellerId, conversationId, null, 20);
        }

        private void assertSingleMessage(ConversationDTOs.ConversationDetail detail, ExpectedMessage expected) {
            assertThat(detail.messages())
                    .hasSize(1)
                    .first()
                    .extracting(
                            ConversationDTOs.ChatMessage::id,
                            ConversationDTOs.ChatMessage::role,
                            ConversationDTOs.ChatMessage::content)
                    .containsExactly(expected.id(), expected.role(), expected.content());
        }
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

    private String messagePayload(MessagePayloadSpec spec) throws Exception {
        return objectMapper.writeValueAsString(Map.of(
                "id", spec.id(),
                "messageId", spec.id(),
                "role", spec.role(),
                "content", spec.content(),
                "createdAt", spec.createdAt()
        ));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private void stubConversationPublish() {
        when(redisTemplate.opsForStream()).thenReturn(streamOperations);
        when(streamOperations.add(anyString(), anyMap())).thenReturn(RecordId.of("1-0"));
    }

    @SuppressWarnings("unchecked")
    private void stubHistoryAppendAndPublish() {
        when(redisTemplate.execute(any(RedisScript.class), anyList(), anyString(), anyString(), anyString()))
                .thenReturn(1L);
        stubConversationPublish();
    }
}
