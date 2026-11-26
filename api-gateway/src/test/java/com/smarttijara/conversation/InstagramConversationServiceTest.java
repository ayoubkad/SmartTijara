package com.smarttijara.conversation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.smarttijara.auth.SellerRepository;
import com.smarttijara.instagram.InstagramCustomerProfileService;
import com.smarttijara.instagram.InstagramSourceMetadata;
import com.smarttijara.webhook.EvolutionApiService;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Pageable;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class InstagramConversationServiceTest {
    private final UUID sellerId = UUID.randomUUID();
    private final UUID integrationId = UUID.randomUUID();
    private final UUID conversationId = UUID.randomUUID();
    private final Instant receivedAt = Instant.parse("2026-10-03T10:00:00Z");
    private final ConversationRepository conversations = mock(ConversationRepository.class);
    private final ConversationMessageRepository messages = mock(ConversationMessageRepository.class);
    private final SellerRepository sellers = mock(SellerRepository.class);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final EvolutionApiService evolution = mock(EvolutionApiService.class);
    private final InstagramMessagingGateway instagram = mock(InstagramMessagingGateway.class);
    private final ConversationAiTurnService aiTurns = mock(ConversationAiTurnService.class);
    private final InstagramCustomerProfileService profileService = mock(InstagramCustomerProfileService.class);
    private final ConversationService service = new ConversationService(conversations, sellers, redis, evolution,
            new ObjectMapper().registerModule(new JavaTimeModule()));
    private Conversation conversation;

    @BeforeEach
    void setUp() {
        service.setInstagramSupport(messages, instagram);
        service.setProviderAiSupport(aiTurns);
        service.setInstagramCustomerProfileService(profileService);
        conversation = new Conversation();
        conversation.setId(conversationId);
        conversation.setSellerId(sellerId);
        conversation.setChannel("INSTAGRAM");
        conversation.setIntegrationId(integrationId);
        conversation.setProviderExternalId("17841400000123456");
        conversation.setStatus(MessageClassifier.REQUIRES_ATTENTION);
        conversation.setLastActivity(receivedAt);
        when(conversations.findBySellerIdAndIntegrationIdAndChannelAndProviderExternalId(
                sellerId, integrationId, "INSTAGRAM", conversation.getProviderExternalId()))
                .thenReturn(Optional.of(conversation));
        when(conversations.findBySellerIdAndId(sellerId, conversationId)).thenReturn(Optional.of(conversation));
        when(conversations.findOwnedChannel(sellerId, conversationId)).thenReturn(Optional.of("INSTAGRAM"));
        when(conversations.lockBySellerIdAndId(sellerId, conversationId)).thenReturn(Optional.of(conversation));
        when(conversations.save(conversation)).thenReturn(conversation);
    }

    @Test
    void incomingMessageUsesProviderIdentityAndPublishesTheSharedInboxEvents() {
        stubPublish();
        when(messages.insertIfAbsent(sellerId, conversationId, integrationId, "mid.1", "CUSTOMER", "Salam",
                receivedAt, null)).thenReturn(1);

        var summary = service.recordProviderMessage(sellerId, integrationId, "INSTAGRAM",
                conversation.getProviderExternalId(), "mid.1", "Salam", "CUSTOMER", receivedAt);

        assertThat(summary.channel()).isEqualTo("INSTAGRAM");
        assertThat(summary.customerPhone()).isNull();
        assertThat(summary.providerExternalId()).isEqualTo("17841400000123456");
        assertThat(summary.status()).isEqualTo(MessageClassifier.REQUIRES_ATTENTION);
        assertThat(summary.lastCustomerMessageAt()).isEqualTo(receivedAt);
        assertThat(summary.lastMessageId()).isEqualTo("mid.1");
        verify(redis).convertAndSend(eq(ConversationStreamConstants.PUB_CHANNEL_PREFIX + sellerId),
                org.mockito.ArgumentMatchers.contains("\"event\":\"message\""));
        verify(redis).convertAndSend(eq(ConversationStreamConstants.PUB_CHANNEL_PREFIX + sellerId),
                org.mockito.ArgumentMatchers.contains("\"event\":\"conversation\""));
        verifyNoInteractions(evolution, instagram, sellers);
    }

    @Test void auxiliaryMessageDoesNotChangeCustomerWindowBusinessStatusOrDebounceLane() {
        stubPublish();
        conversation.setStatus(MessageClassifier.HOT_LEAD);
        conversation.setLastCustomerMessageAt(receivedAt.minusSeconds(50));
        conversation.setLastMessage("Previous customer message");
        var metadata = new InstagramSourceMetadata(InstagramSourceMetadata.Kind.AUXILIARY_EVENT,
                InstagramSourceMetadata.Subtype.REFERRAL, 0);
        when(messages.insertWithSourceMetadata(sellerId, conversationId, integrationId, "mid.referral", "CUSTOMER",
                "[Événement Instagram]", receivedAt, null, "AUXILIARY_EVENT", "REFERRAL", 0)).thenReturn(1);

        var summary = service.recordProviderMessage(sellerId, integrationId, "INSTAGRAM", conversation.getProviderExternalId(),
                "mid.referral", "[Événement Instagram]", "CUSTOMER", receivedAt, metadata);

        assertThat(summary.status()).isEqualTo(MessageClassifier.HOT_LEAD);
        assertThat(summary.lastCustomerMessageAt()).isEqualTo(receivedAt.minusSeconds(50));
        assertThat(summary.lastMessage()).isEqualTo("Previous customer message");
        assertThat(summary.lastActivity()).isEqualTo(receivedAt);
        verify(conversations, never()).save(any());
        verifyNoInteractions(aiTurns, evolution, instagram, sellers, redis);
    }

    @Test void auxiliaryFirstEventCannotInventAnEmptyBusinessConversation() {
        when(conversations.findBySellerIdAndIntegrationIdAndChannelAndProviderExternalId(sellerId, integrationId,
                "INSTAGRAM", conversation.getProviderExternalId())).thenReturn(Optional.empty());
        var metadata = new InstagramSourceMetadata(InstagramSourceMetadata.Kind.AUXILIARY_EVENT,
                InstagramSourceMetadata.Subtype.REFERRAL, 0);
        assertThat(service.recordProviderMessage(sellerId, integrationId, "INSTAGRAM", conversation.getProviderExternalId(),
                "mid.referral", "[Événement Instagram]", "CUSTOMER", receivedAt, metadata)).isNull();
        verify(conversations, never()).insertProviderConversation(any(), any(), any(), anyString(), any());
        verifyNoInteractions(messages, aiTurns, redis, evolution, instagram, sellers);
    }

    @Test void quickReplyPhoneStaysUserTextAndNeverBecomesInstagramRoutingIdentity() {
        stubPublish(); conversation.setStatus(MessageClassifier.AI_HANDLING);
        var metadata = new InstagramSourceMetadata(InstagramSourceMetadata.Kind.SUPPORTED_TEXT,
                InstagramSourceMetadata.Subtype.QUICK_REPLY, 0);
        String syntheticPhone = "+212600000001";
        when(messages.insertWithSourceMetadata(sellerId, conversationId, integrationId, "mid.phone", "CUSTOMER",
                syntheticPhone, receivedAt, null, "SUPPORTED_TEXT", "QUICK_REPLY", 0)).thenReturn(1);
        var summary = service.recordProviderMessage(sellerId, integrationId, "INSTAGRAM", conversation.getProviderExternalId(),
                "mid.phone", syntheticPhone, "CUSTOMER", receivedAt, metadata);
        assertThat(summary.customerPhone()).isNull();
        assertThat(summary.providerExternalId()).isEqualTo(conversation.getProviderExternalId());
        assertThat(summary.lastMessage()).isEqualTo(syntheticPhone);
        verify(aiTurns).queue(sellerId, conversationId, "mid.phone");
        verify(redis).convertAndSend(eq(ConversationStreamConstants.PUB_CHANNEL_PREFIX + sellerId),
                org.mockito.ArgumentMatchers.contains("\\\"sourceSubtype\\\":\\\"QUICK_REPLY\\\""));
    }

    @Test void legacyUnknownPlaceholderIsPresentedWithoutAnInventedAttachmentType() {
        conversation.setLastMessage(InstagramSourceMetadata.LEGACY_ATTACHMENT_PLACEHOLDER);
        conversation.setLastMessageRole("CUSTOMER");
        when(messages.history(eq(sellerId), eq(conversationId), eq(Long.MAX_VALUE), any(Pageable.class))).thenReturn(List.of());
        var detail = service.detail(sellerId, conversationId, null, 20);
        assertThat(detail.summary().lastMessage()).contains("non identifié").doesNotContain("Pièce jointe");
        assertThat(detail.messages()).hasSize(1);
        assertThat(detail.messages().get(0).sourceKind()).isEqualTo("UNKNOWN_EVENT");
        assertThat(detail.messages().get(0).sourceSubtype()).isEqualTo("LEGACY_UNKNOWN");
        assertThat(detail.messages().get(0).content()).contains("non identifié").doesNotContain("Pièce jointe");
    }

    @Test
    void replayDoesNotChangeSummaryOrPublishAgain() {
        conversation.setLastMessage("Already persisted");
        conversation.setLastMessageId("mid.1");

        service.recordProviderMessage(sellerId, integrationId, "INSTAGRAM", conversation.getProviderExternalId(),
                "mid.1", "Replay content", "CUSTOMER", receivedAt.plusSeconds(500));

        assertThat(conversation.getLastMessage()).isEqualTo("Already persisted");
        assertThat(conversation.getLastActivity()).isEqualTo(receivedAt);
        verify(conversations, never()).save(any());
        verifyNoInteractions(redis, evolution, instagram, aiTurns);
    }

    @Test
    void aiManagedInstagramCustomerMessageQueuesTheExistingAiWorker() {
        stubPublish();
        conversation.setStatus(MessageClassifier.AI_HANDLING);
        when(messages.insertIfAbsent(sellerId, conversationId, integrationId, "mid.ai", "CUSTOMER", "Salam",
                receivedAt, null)).thenReturn(1);

        var summary = service.recordProviderMessage(sellerId, integrationId, "INSTAGRAM",
                conversation.getProviderExternalId(), "mid.ai", "Salam", "CUSTOMER", receivedAt);

        assertThat(summary.status()).isEqualTo(MessageClassifier.AI_HANDLING);
        verify(aiTurns).queue(sellerId, conversationId, "mid.ai");
        verifyNoInteractions(evolution, instagram);
    }

    @Test
    void humanTakeoverPreventsAutomaticAiDispatch() {
        stubPublish();
        conversation.setStatus(MessageClassifier.HUMAN_TAKEN);
        when(messages.insertIfAbsent(sellerId, conversationId, integrationId, "mid.human", "CUSTOMER", "Salam",
                receivedAt, null)).thenReturn(1);

        var summary = service.recordProviderMessage(sellerId, integrationId, "INSTAGRAM",
                conversation.getProviderExternalId(), "mid.human", "Salam", "CUSTOMER", receivedAt);

        assertThat(summary.status()).isEqualTo(MessageClassifier.HUMAN_TAKEN);
        verify(aiTurns).queue(sellerId, conversationId, "mid.human");
        verifyNoInteractions(evolution, instagram);
    }

    @Test
    void customerMessageDuringHumanTakeoverPreservesLastActivityTimer() {
        stubPublish();
        conversation.setStatus(MessageClassifier.HUMAN_TAKEN);
        Instant takeoverActivity = Instant.parse("2026-10-03T10:00:00Z");
        conversation.setLastActivity(takeoverActivity);
        Instant customerMessageTime = Instant.parse("2026-10-03T10:02:00Z");
        when(messages.insertIfAbsent(sellerId, conversationId, integrationId, "mid.c1", "CUSTOMER", "Still there?",
                customerMessageTime, null)).thenReturn(1);

        var summary = service.recordProviderMessage(sellerId, integrationId, "INSTAGRAM",
                conversation.getProviderExternalId(), "mid.c1", "Still there?", "CUSTOMER", customerMessageTime);

        assertThat(summary.status()).isEqualTo(MessageClassifier.HUMAN_TAKEN);
        assertThat(conversation.getLastActivity()).isEqualTo(takeoverActivity);
        verify(aiTurns).queue(sellerId, conversationId, "mid.c1");
    }

    @Test
    void merchantManualReplyRefreshesLastActivityTimer() {
        stubPublish();
        conversation.setStatus(MessageClassifier.HUMAN_TAKEN);
        Instant oldActivity = Instant.parse("2026-10-03T10:00:00Z");
        conversation.setLastActivity(oldActivity);
        when(instagram.sendText(eq(sellerId), eq(integrationId), eq(conversation.getProviderExternalId()),
                eq("Hello from merchant"), any())).thenReturn("mid.outbound.1");
        when(messages.insertIfAbsent(eq(sellerId), eq(conversationId), eq(integrationId), eq("mid.outbound.1"),
                eq("HUMAN"), eq("Hello from merchant"), any(), eq("client-corr-1"))).thenReturn(1);

        var summary = service.sendMessage(sellerId, conversationId, "Hello from merchant", "client-corr-1");

        assertThat(summary.status()).isEqualTo(MessageClassifier.HUMAN_TAKEN);
        assertThat(conversation.getLastActivity()).isAfter(oldActivity);
        assertThat(conversation.getLastMessage()).isEqualTo("Hello from merchant");
        assertThat(conversation.getLastMessageRole()).isEqualTo("HUMAN");
    }

    @Test
    void takeoverAndResolveCancelPendingSourcesButReleaseNeverRequeuesThem() {
        stubPublish();
        conversation.setStatus(MessageClassifier.AI_HANDLING);
        service.takeover(sellerId, conversationId);
        verify(aiTurns).cancelPending(sellerId, conversationId);
        service.release(sellerId, conversationId);
        assertThat(conversation.getStatus()).isEqualTo(MessageClassifier.AI_HANDLING);
        verify(aiTurns, org.mockito.Mockito.times(1)).cancelPending(sellerId, conversationId);
        service.resolve(sellerId, conversationId);
        verify(aiTurns, org.mockito.Mockito.times(2)).cancelPending(sellerId, conversationId);
        verify(aiTurns, never()).queue(any(), any(), anyString());
    }

    @Test
    void customerEscalationPreservesAttentionAndSkipsAi() {
        stubPublish();
        conversation.setStatus(MessageClassifier.AI_HANDLING);
        when(messages.insertIfAbsent(sellerId, conversationId, integrationId, "mid.escalate", "CUSTOMER", "human",
                receivedAt, null)).thenReturn(1);

        var summary = service.recordProviderMessage(sellerId, integrationId, "INSTAGRAM",
                conversation.getProviderExternalId(), "mid.escalate", "human", "CUSTOMER", receivedAt);

        assertThat(summary.status()).isEqualTo(MessageClassifier.REQUIRES_ATTENTION);
        verifyNoInteractions(aiTurns, evolution, instagram);
    }

    @Test
    void foreignIntegrationCannotCreateOrPersistTenantHistory() {
        UUID foreignSeller = UUID.randomUUID();
        when(conversations.findBySellerIdAndIntegrationIdAndChannelAndProviderExternalId(
                foreignSeller, integrationId, "INSTAGRAM", conversation.getProviderExternalId()))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.recordProviderMessage(foreignSeller, integrationId, "INSTAGRAM",
                conversation.getProviderExternalId(), "mid.1", "Salam", "CUSTOMER", receivedAt))
                .isInstanceOf(IllegalArgumentException.class);

        verifyNoInteractions(messages, redis, evolution, instagram);
    }

    @Test
    void delayedWebhookPersistsHistoryWithoutMovingLastMessageOrReplyWindowBackwards() {
        stubPublish();
        conversation.setLastMessage("Latest message");
        conversation.setLastMessageId("mid.latest");
        conversation.setLastCustomerMessageAt(receivedAt);
        Instant earlier = receivedAt.minusSeconds(60);
        when(messages.insertIfAbsent(sellerId, conversationId, integrationId, "mid.earlier", "CUSTOMER", "Earlier",
                earlier, null)).thenReturn(1);

        service.recordProviderMessage(sellerId, integrationId, "INSTAGRAM", conversation.getProviderExternalId(),
                "mid.earlier", "Earlier", "CUSTOMER", earlier);

        assertThat(conversation.getLastMessage()).isEqualTo("Latest message");
        assertThat(conversation.getLastCustomerMessageAt()).isEqualTo(receivedAt);
        assertThat(conversation.getLastActivity()).isEqualTo(receivedAt);
        verify(messages).insertIfAbsent(sellerId, conversationId, integrationId, "mid.earlier", "CUSTOMER", "Earlier",
                earlier, null);
    }

    @Test
    void delayedWebhookDoesNotUndoAMoreRecentMerchantResolution() {
        stubPublish();
        conversation.setStatus(MessageClassifier.RESOLVED);
        Instant earlier = receivedAt.minusSeconds(60);
        when(messages.insertIfAbsent(sellerId, conversationId, integrationId, "mid.earlier", "CUSTOMER", "Earlier",
                earlier, null)).thenReturn(1);

        service.recordProviderMessage(sellerId, integrationId, "INSTAGRAM", conversation.getProviderExternalId(),
                "mid.earlier", "Earlier", "CUSTOMER", earlier);

        assertThat(conversation.getStatus()).isEqualTo(MessageClassifier.RESOLVED);
    }

    @Test
    void manualInstagramReplyDispatchesToItsIntegrationAndPersistsProviderMessageId() {
        stubPublish();
        conversation.setStatus(MessageClassifier.HUMAN_TAKEN);
        conversation.setLastCustomerMessageAt(receivedAt);
        when(instagram.sendText(sellerId, integrationId, conversation.getProviderExternalId(), "Reply", receivedAt))
                .thenReturn("mid.sent");
        when(messages.insertIfAbsent(eq(sellerId), eq(conversationId), eq(integrationId), eq("mid.sent"),
                eq("HUMAN"), eq("Reply"), any(Instant.class), eq("client-1"))).thenReturn(1);

        var summary = service.sendMessage(sellerId, conversationId, " Reply ", "client-1");

        assertThat(summary.lastMessageId()).isEqualTo("mid.sent");
        assertThat(summary.lastMessageRole()).isEqualTo("HUMAN");
        assertThat(summary.status()).isEqualTo(MessageClassifier.HUMAN_TAKEN);
        verify(instagram).sendText(sellerId, integrationId, conversation.getProviderExternalId(), "Reply", receivedAt);
        verify(conversations).lockBySellerIdAndId(sellerId, conversationId);
        verifyNoInteractions(evolution, sellers);
    }

    @Test
    void providerSendFailurePreservesHistoryAndConversation() {
        conversation.setStatus(MessageClassifier.HUMAN_TAKEN);
        conversation.setLastCustomerMessageAt(receivedAt);
        conversation.setLastMessage("Preserved");
        when(instagram.sendText(any(), any(), anyString(), anyString(), any()))
                .thenThrow(new ResponseStatusException(HttpStatus.CONFLICT, "INSTAGRAM_REPLY_WINDOW_CLOSED"));

        assertThatThrownBy(() -> service.sendMessage(sellerId, conversationId, "Reply", "client-1"))
                .isInstanceOf(ResponseStatusException.class);

        assertThat(conversation.getLastMessage()).isEqualTo("Preserved");
        verifyNoInteractions(messages, redis, evolution, sellers);
        verify(conversations, never()).save(any());
    }

    @Test
    void explicitInstagramReleaseReturnsHumanConversationToExistingAiMode() {
        stubPublish();
        conversation.setStatus(MessageClassifier.HUMAN_TAKEN);
        conversation.setPreviousStatus(MessageClassifier.AI_HANDLING);
        conversation.setLastMessageRole("HUMAN");

        assertThat(service.release(sellerId, conversationId).status()).isEqualTo(MessageClassifier.AI_HANDLING);
        verifyNoInteractions(aiTurns);
    }

    @Test
    void explicitInstagramReleaseEnablesPreviouslyManualOnlyConversationWithoutReplayingOldMessages() {
        stubPublish();
        conversation.setStatus(MessageClassifier.HUMAN_TAKEN);
        conversation.setPreviousStatus(MessageClassifier.REQUIRES_ATTENTION);
        conversation.setLastMessageRole("CUSTOMER");

        assertThat(service.release(sellerId, conversationId).status()).isEqualTo(MessageClassifier.AI_HANDLING);
        verifyNoInteractions(aiTurns);
    }

    @Test
    void newerCustomerTurnDelayedPastAiReplyStillQueuesWithoutMovingSummaryBackwards() {
        stubPublish();
        conversation.setStatus(MessageClassifier.AI_HANDLING);
        conversation.setLastActivity(receivedAt.plusSeconds(20));
        conversation.setLastCustomerMessageAt(receivedAt.minusSeconds(10));
        conversation.setLastMessageRole("AI");
        conversation.setLastMessage("Latest AI reply");
        when(messages.insertIfAbsent(sellerId, conversationId, integrationId, "mid.delayed", "CUSTOMER", "Salam",
                receivedAt, null)).thenReturn(1);

        service.recordProviderMessage(sellerId, integrationId, "INSTAGRAM", conversation.getProviderExternalId(),
                "mid.delayed", "Salam", "CUSTOMER", receivedAt);

        verify(aiTurns).queue(sellerId, conversationId, "mid.delayed");
        assertThat(conversation.getLastActivity()).isEqualTo(receivedAt.plusSeconds(20));
        assertThat(conversation.getLastMessageRole()).isEqualTo("AI");
    }

    @Test
    void scheduledReleaseAutoReleasesInstagramHumanTakeover() {
        stubPublish();
        conversation.setStatus(MessageClassifier.HUMAN_TAKEN);
        conversation.setPreviousStatus(MessageClassifier.HOT_LEAD);
        when(conversations.findStuckHumanTakenConversations(any())).thenReturn(List.of(conversation));

        service.autoReleaseStuckConversations();

        assertThat(conversation.getStatus()).isEqualTo(MessageClassifier.HOT_LEAD);
        assertThat(conversation.getPreviousStatus()).isNull();
        verify(conversations).save(conversation);
    }

    @Test
    void instagramPhoneEditIsRejectedBeforeAnyCustomerChange() {
        conversation.setCustomerName("Preserved");

        assertThatThrownBy(() -> service.updateCustomer(sellerId, conversationId, "Changed", "0600000000"))
                .isInstanceOf(ResponseStatusException.class);

        assertThat(conversation.getCustomerName()).isEqualTo("Preserved");
        assertThat(conversation.getCustomerPhone()).isNull();
        verify(conversations, never()).save(any());
    }

    @Test
    void durableHistoryUsesSellerScopedCursorAndDoesNotReadWhatsAppRedisHistory() {
        ConversationMessage latest = row(30L, "mid.30");
        ConversationMessage previous = row(20L, "mid.20");
        ConversationMessage extra = row(10L, "mid.10");
        when(messages.history(eq(sellerId), eq(conversationId), eq(Long.MAX_VALUE), any(Pageable.class)))
                .thenReturn(List.of(latest, previous, extra));

        var detail = service.detail(sellerId, conversationId, null, 2);

        assertThat(detail.messages()).extracting(ConversationDTOs.ChatMessage::id).containsExactly("mid.20", "mid.30");
        assertThat(detail.nextCursor()).isEqualTo("20");
        verifyNoInteractions(redis, evolution, instagram, sellers);
    }

    @Test
    void deleteConversationDetachesOrdersDeletesConversationAndCleansAvatar() {
        conversation.setCustomerAvatarPublicId("smarttijara/avatars/seller/ig_123");

        service.deleteConversation(sellerId, conversationId);

        verify(conversations).detachOrdersFromConversation(conversationId);
        verify(conversations).delete(conversation);
        verify(profileService).deleteAvatarAsync("smarttijara/avatars/seller/ig_123");
        verify(redis).delete("smarttijara:conversation:previous-status:" + conversationId);
    }

    @Test
    void inboundCustomerMessageTriggersProfileEnrichmentWhenMissingOrStale() {
        stubPublish();
        conversation.setProfileUpdatedAt(null);
        when(messages.insertIfAbsent(any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(1);

        service.recordProviderMessage(sellerId, integrationId, "INSTAGRAM",
                conversation.getProviderExternalId(), "mid.inbound.enrich", "Hello", "CUSTOMER", receivedAt);

        verify(profileService).enrichCustomerProfileAsync(sellerId, conversationId, conversation.getProviderExternalId());
    }

    private ConversationMessage row(long id, String mid) {
        ConversationMessage message = mock(ConversationMessage.class);
        when(message.getId()).thenReturn(id);
        when(message.toChatMessage()).thenReturn(new ConversationDTOs.ChatMessage(
                mid, "CUSTOMER", "Message", receivedAt, null, null, null, null, null, null, null, null, null));
        return message;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private void stubPublish() {
        StreamOperations streams = mock(StreamOperations.class);
        when(redis.opsForStream()).thenReturn(streams);
        when(streams.add(anyString(), anyMap())).thenReturn(RecordId.of("1-0"));
    }
}
