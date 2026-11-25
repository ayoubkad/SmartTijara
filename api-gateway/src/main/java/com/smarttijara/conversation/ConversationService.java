package com.smarttijara.conversation;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.auth.SellerRepository;
import com.smarttijara.conversation.ConversationCommands.AiReplyHistoryEntry;
import com.smarttijara.conversation.ConversationCommands.ConversationCountsQuery;
import com.smarttijara.conversation.ConversationCommands.ConversationDetailQuery;
import com.smarttijara.conversation.ConversationCommands.ConversationListQuery;
import com.smarttijara.conversation.ConversationCommands.ConversationReopenCommand;
import com.smarttijara.conversation.ConversationCommands.ConversationUpsertCommand;
import com.smarttijara.conversation.ConversationCommands.CustomerLookupQuery;
import com.smarttijara.conversation.ConversationCommands.CustomerPageQuery;
import com.smarttijara.conversation.ConversationCommands.HistoryAppendCommand;
import com.smarttijara.conversation.ConversationCommands.ManualMessageCommand;
import com.smarttijara.conversation.ConversationCommands.ProviderAiUpdateCommand;
import com.smarttijara.conversation.ConversationCommands.ProviderMessageCommand;
import com.smarttijara.conversation.ConversationCommands.ReleaseStatusSpec;
import com.smarttijara.conversation.ConversationCommands.RuntimeAdapters;
import com.smarttijara.conversation.ConversationCommands.WhatsAppReplyCommand;
import com.smarttijara.instagram.InstagramCustomerProfileService;
import com.smarttijara.instagram.InstagramSourceMetadata;
import com.smarttijara.order.WhatsAppPurchaseService;
import com.smarttijara.webhook.EvolutionApiService;
import java.time.Instant;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.data.domain.Page;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.lang.Nullable;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** Public transactional facade orchestrating conversation reads, lifecycle, provider sync, and outbound dispatch. */
@Service
public class ConversationService {
    private final RuntimeAdapters adapters = new RuntimeAdapters();
    private final ConversationPersistenceGateway persistence;
    private final ConversationMessagePublisher publisher;
    private final ConversationReadService readService;
    private final ConversationLifecycleService lifecycleService;
    private final ProviderHistorySyncService historySync;
    private final WhatsAppOutboundDispatcher outboundDispatcher;

    public ConversationService(
            ConversationRepository conversationRepository,
            SellerRepository sellerRepository,
            StringRedisTemplate redisTemplate,
            EvolutionApiService evolutionApiService,
            ObjectMapper objectMapper) {
        this.persistence = new ConversationPersistenceGateway(conversationRepository, sellerRepository, redisTemplate, adapters);
        this.publisher = new ConversationMessagePublisher(persistence, objectMapper);
        this.readService = new ConversationReadService(persistence, objectMapper);
        this.lifecycleService = new ConversationLifecycleService(persistence, publisher);
        this.historySync = new ProviderHistorySyncService(persistence, publisher, objectMapper);
        this.outboundDispatcher = new WhatsAppOutboundDispatcher(persistence, publisher, historySync, evolutionApiService);
    }

    @Autowired
    public void setWhatsAppOutboundPersistence(JdbcTemplate jdbc, PlatformTransactionManager manager) {
        adapters.outboundJdbc = jdbc;
        adapters.outboundTransaction = new TransactionTemplate(manager);
        adapters.outboundTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Autowired(required = false)
    public void setWhatsAppPurchases(WhatsAppPurchaseService whatsAppPurchases) {
        adapters.whatsAppPurchases = whatsAppPurchases;
    }

    @Autowired(required = false)
    public void setMedia(ConversationMediaRepository media) {
        adapters.media = media;
    }

    @Autowired(required = false)
    public void setReplyMetrics(AiReplyMetrics replyMetrics) {
        adapters.replyMetrics = replyMetrics;
    }

    @Autowired(required = false)
    public void setProviderAiSupport(ConversationAiTurnService aiTurns) {
        adapters.aiTurns = aiTurns;
    }

    /** Optional adapter injection preserves the existing WhatsApp-only constructor. */
    @Autowired(required = false)
    public void setInstagramSupport(
            ConversationMessageRepository providerMessages, InstagramMessagingGateway instagramMessagingGateway) {
        adapters.providerMessages = providerMessages;
        adapters.instagramMessagingGateway = instagramMessagingGateway;
    }

    @Autowired(required = false)
    public void setInstagramCustomerProfileService(InstagramCustomerProfileService instagramCustomerProfileService) {
        adapters.instagramCustomerProfileService = instagramCustomerProfileService;
    }

    @Value("${smarttijara.conversation.auto-release-minutes:5}")
    void setAutoReleaseMinutes(int autoReleaseMinutes) {
        adapters.autoReleaseMinutes = autoReleaseMinutes;
    }

    @Transactional(readOnly = true)
    public Page<ConversationDTOs.ConversationSummary> list(UUID sellerId, String status, int page, int size) {
        return list(sellerId, status, page, size, null);
    }

    @Transactional(readOnly = true)
    public Page<ConversationDTOs.ConversationSummary> list(
            UUID sellerId, String status, int page, int size, @Nullable String channel) {
        return readService.list(new ConversationListQuery(sellerId, status, page, size, channel));
    }

    @Transactional(readOnly = true)
    public ConversationDTOs.ConversationCounts counts(UUID sellerId) {
        return counts(sellerId, null);
    }

    @Transactional(readOnly = true)
    public ConversationDTOs.ConversationCounts counts(UUID sellerId, @Nullable String channel) {
        return readService.counts(new ConversationCountsQuery(sellerId, channel));
    }

    @Transactional(readOnly = true)
    public ConversationDTOs.ConversationDetail detail(UUID sellerId, UUID conversationId, String before, int limit) {
        return readService.detail(new ConversationDetailQuery(sellerId, conversationId, before, limit));
    }

    @Transactional
    public ConversationDTOs.ConversationSummary takeover(UUID sellerId, UUID conversationId) {
        return lifecycleService.takeover(sellerId, conversationId);
    }

    @Transactional
    public ConversationDTOs.ConversationSummary sendMessage(
            UUID sellerId, UUID conversationId, String message, String clientSideCorrelationId) {
        return outboundDispatcher.sendMessage(
                new ManualMessageCommand(sellerId, conversationId, message, clientSideCorrelationId));
    }

    /** Called only after the provider adapter has resolved the stored integration owner. */
    @Transactional
    public ConversationDTOs.ConversationSummary recordProviderMessage(UUID sellerId, UUID integrationId,
            String channel, String externalId, String mid, String content, String role, Instant occurredAt) {
        return recordProviderMessage(sellerId, integrationId, channel, externalId, mid, content, role, occurredAt, null);
    }

    @Transactional
    public ConversationDTOs.ConversationSummary recordProviderMessage(UUID sellerId, UUID integrationId,
            String channel, String externalId, String mid, String content, String role, Instant occurredAt,
            InstagramSourceMetadata sourceMetadata) {
        return historySync.recordProviderMessage(new ProviderMessageCommand(
                sellerId, integrationId, channel, externalId, mid, content, role, occurredAt, sourceMetadata));
    }

    /** Publication boundary for an AI reply already durably stored by the provider adapter. */
    public void publishProviderAiUpdate(Conversation conversation, String mid, String content,
            String deliveryStatus, Instant occurredAt, String requestId) {
        publishProviderAiUpdate(conversation, mid, content, deliveryStatus, occurredAt, requestId, AiReplyMetadata.LEGACY);
    }

    public void publishProviderAiUpdate(Conversation conversation, String mid, String content,
            String deliveryStatus, Instant occurredAt, String requestId, AiReplyMetadata metadata) {
        publisher.publishProviderAiUpdate(new ProviderAiUpdateCommand(
                conversation, mid, content, deliveryStatus, occurredAt, requestId, metadata));
    }

    public void publishProviderConversationUpdate(Conversation conversation) {
        publisher.publishProviderConversationUpdate(conversation);
    }

    public void publishProviderMediaUpdate(UUID sellerId, UUID conversationId, String providerMessageId) {
        publisher.publishProviderMediaUpdate(sellerId, conversationId, providerMessageId);
    }

    @Transactional
    public ConversationDTOs.ConversationSummary recordAiReply(UUID sellerId, String customerPhone, String agentReply) {
        return recordAiReply(sellerId, customerPhone, agentReply, AiReplyMetadata.LEGACY);
    }

    @Transactional
    public ConversationDTOs.ConversationSummary recordAiReply(
            UUID sellerId, String customerPhone, String agentReply, AiReplyMetadata metadata) {
        return historySync.recordAiReply(new AiReplyHistoryEntry(sellerId, customerPhone, agentReply, metadata, null));
    }

    public record WhatsAppMediaReplyRequest(
            UUID sellerId,
            String customerPhone,
            String reply,
            boolean escalationNotice,
            @Nullable UUID expectedConversationId,
            @Nullable Long expectedAiEpoch,
            AiReplyMetadata metadata,
            @Nullable String sourceMessageId,
            java.util.List<com.smarttijara.product.OutboundProductMedia> attachments) {}

    /** Serialize the send boundary with human takeover; only provider-accepted replies become AI history. */
    public boolean dispatchWhatsAppAiReply(UUID sellerId, String customerPhone, String reply,
            @Nullable String mediaUrl, @Nullable String mediaType, boolean escalationNotice) {
        return dispatchWhatsAppAiReply(sellerId, customerPhone, reply, mediaUrl, mediaType, escalationNotice, null, null);
    }

    public boolean dispatchWhatsAppAiReply(UUID sellerId, String customerPhone, String reply,
            @Nullable String mediaUrl, @Nullable String mediaType, boolean escalationNotice,
            @Nullable UUID expectedConversationId, @Nullable Long expectedAiEpoch) {
        return dispatchWhatsAppAiReply(sellerId, customerPhone, reply, mediaUrl, mediaType, escalationNotice,
                expectedConversationId, expectedAiEpoch, AiReplyMetadata.LEGACY);
    }

    public boolean dispatchWhatsAppAiReply(UUID sellerId, String customerPhone, String reply,
            @Nullable String mediaUrl, @Nullable String mediaType, boolean escalationNotice,
            @Nullable UUID expectedConversationId, @Nullable Long expectedAiEpoch, AiReplyMetadata metadata) {
        return dispatchWhatsAppAiReply(sellerId, customerPhone, reply, mediaUrl, mediaType, escalationNotice,
                expectedConversationId, expectedAiEpoch, metadata, null);
    }

    public boolean dispatchWhatsAppAiReply(UUID sellerId, String customerPhone, String reply,
            @Nullable String mediaUrl, @Nullable String mediaType, boolean escalationNotice,
            @Nullable UUID expectedConversationId, @Nullable Long expectedAiEpoch, AiReplyMetadata metadata,
            @Nullable String sourceMessageId) {
        return outboundDispatcher.dispatchWhatsAppAiReply(new WhatsAppReplyCommand(
                sellerId, customerPhone, reply, mediaUrl, mediaType, escalationNotice,
                expectedConversationId, expectedAiEpoch, metadata, sourceMessageId, java.util.List.of()));
    }

    public boolean dispatchWhatsAppAiReply(WhatsAppMediaReplyRequest request) {
        return outboundDispatcher.dispatchWhatsAppAiReply(new WhatsAppReplyCommand(
                request.sellerId(), request.customerPhone(), request.reply(), null, null, request.escalationNotice(),
                request.expectedConversationId(), request.expectedAiEpoch(), request.metadata(),
                request.sourceMessageId(), request.attachments()));
    }

    @Transactional
    public ConversationDTOs.ConversationSummary escalateToRequiresAttention(
            UUID sellerId, String customerPhone, @Nullable String reason) {
        return lifecycleService.escalateToRequiresAttention(sellerId, customerPhone, reason);
    }

    @Transactional
    public ConversationDTOs.ConversationSummary recordMerchantReply(
            UUID sellerId, String customerPhone, String merchantReply) {
        return historySync.recordMerchantReply(sellerId, customerPhone, merchantReply);
    }

    @Transactional
    public ConversationDTOs.ConversationSummary release(UUID sellerId, UUID conversationId) {
        return lifecycleService.release(sellerId, conversationId);
    }

    @Transactional
    @CacheEvict(value = "dashboard", key = "#sellerId")
    public ConversationDTOs.ConversationSummary resolve(UUID sellerId, UUID conversationId) {
        return lifecycleService.resolve(sellerId, conversationId);
    }

    @Transactional
    @CacheEvict(value = "dashboard", key = "#sellerId")
    public void reopenIfResolved(
            UUID sellerId, String customerPhone, String newStatus, String lastMessage, String messageId) {
        lifecycleService.reopenIfResolved(new ConversationReopenCommand(
                sellerId, customerPhone, newStatus, lastMessage, messageId));
    }

    @Transactional
    public ConversationDTOs.ConversationSummary createCustomer(UUID sellerId, String name, String rawPhone) {
        return lifecycleService.createCustomer(sellerId, name, rawPhone);
    }

    @Transactional
    public ConversationDTOs.ConversationSummary upsert(
            UUID sellerId, String customerPhone, String customerName, String lastMessage,
            String lastMessageRole, String status, int priorityDelta, Boolean recordHistory) {
        return upsert(sellerId, customerPhone, customerName, lastMessage, lastMessageRole, status,
                priorityDelta, recordHistory, null, null);
    }

    @Transactional
    public ConversationDTOs.ConversationSummary upsert(
            UUID sellerId, String customerPhone, String customerName, String lastMessage,
            String lastMessageRole, String status, int priorityDelta, Boolean recordHistory,
            String messageId, Instant createdAt) {
        return historySync.upsert(new ConversationUpsertCommand(
                sellerId, customerPhone, customerName, lastMessage, lastMessageRole, status,
                priorityDelta, recordHistory, messageId, createdAt));
    }

    @Scheduled(fixedRateString = "${smarttijara.conversation.auto-release-interval-ms:60000}")
    public void autoReleaseStuckConversations() {
        lifecycleService.autoReleaseStuckConversations();
    }

    public static String whatsAppAiEpochKey(UUID sellerId, UUID conversationId) {
        return "chat:epoch:" + sellerId + ":WHATSAPP:" + conversationId;
    }

    /** Captured while the owned conversation row lock is held by ingress/send; Redis failures fail closed. */
    public long whatsAppAiEpoch(UUID sellerId, UUID conversationId) {
        return persistence.whatsAppAiEpoch(sellerId, conversationId);
    }

    public void requireWhatsAppAvailable(UUID sellerId) {
        persistence.requireWhatsAppAvailable(sellerId);
    }

    public String appendHistory(
            UUID sellerId, String customerPhone, String role, String content, String messageId, Instant createdAt) {
        return appendHistory(sellerId, customerPhone, role, content, messageId, createdAt, null, null);
    }

    String appendHistory(UUID sellerId, String customerPhone, String role, String content, String messageId,
            Instant createdAt, @Nullable UUID conversationId) {
        return appendHistory(sellerId, customerPhone, role, content, messageId, createdAt, conversationId, null);
    }

    String appendHistory(UUID sellerId, String customerPhone, String role, String content, String messageId,
            Instant createdAt, @Nullable UUID conversationId, String clientSideCorrelationId) {
        return appendHistory(sellerId, customerPhone, role, content, messageId, createdAt, conversationId,
                clientSideCorrelationId, AiReplyMetadata.LEGACY);
    }

    String appendHistory(UUID sellerId, String customerPhone, String role, String content, String messageId,
            Instant createdAt, @Nullable UUID conversationId, String clientSideCorrelationId, AiReplyMetadata metadata) {
        return historySync.appendHistory(new HistoryAppendCommand(
                sellerId, customerPhone, role, content, messageId, createdAt, conversationId,
                clientSideCorrelationId, metadata));
    }

    static String resolveReleaseStatus(String previousStatus, String lastMessageRole, String lastMessage) {
        return ConversationCommands.resolveReleaseStatus(
                new ReleaseStatusSpec(previousStatus, lastMessageRole, lastMessage));
    }

    @Transactional(readOnly = true)
    public Page<ConversationDTOs.ConversationSummary> listCustomers(UUID sellerId, int page, int size) {
        return readService.listCustomers(new CustomerPageQuery(sellerId, page, size));
    }

    @Transactional(readOnly = true)
    public ConversationDTOs.ConversationSummary getCustomer(UUID sellerId, UUID customerId) {
        return readService.getCustomer(new CustomerLookupQuery(sellerId, customerId));
    }

    @Transactional
    public ConversationDTOs.ConversationSummary updateCustomer(UUID sellerId, UUID id, String name, String rawPhone) {
        return lifecycleService.updateCustomer(sellerId, id, name, rawPhone);
    }

    @Transactional
    public void deleteConversation(UUID sellerId, UUID conversationId) {
        lifecycleService.deleteConversation(sellerId, conversationId);
    }

    @Transactional
    public void deleteCustomer(UUID sellerId, UUID id) {
        deleteConversation(sellerId, id);
    }
}
