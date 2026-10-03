package com.smarttijara.conversation;

import static com.smarttijara.conversation.ConversationStreamConstants.PUB_CHANNEL_PREFIX;
import static com.smarttijara.conversation.ConversationStreamConstants.STREAM_KEY_PREFIX;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.auth.SellerRepository;
import com.smarttijara.auth.AuthDTOs;
import com.smarttijara.common.LogSanitizer;
import com.smarttijara.common.CustomerMessageSanitizer;
import com.smarttijara.common.PhoneNormalizer;
import com.smarttijara.webhook.EvolutionApiService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.StringUtils;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.web.server.ResponseStatusException;

@Slf4j
@Service
@RequiredArgsConstructor
public class ConversationService {

    private static final Duration HISTORY_LIST_TTL = Duration.ofDays(30);
    private static final Duration IDEMPOTENCY_KEY_TTL = Duration.ofHours(1);
    private static final int DEFAULT_HISTORY_LIMIT = 20;
    private static final int MAX_HISTORY_LIMIT = 50;
    private static final String TERMINAL_FAILURE_LAST_MESSAGE = "⚠️ فشل الرد الآلي - يتطلب تدخل بشري";
    private static final String PREVIOUS_STATUS_KEY_PREFIX = "smarttijara:conversation:previous-status:";
    private static final String DASHBOARD_OVERVIEW_CACHE_KEY_PREFIX = "smarttijara:dashboard:overview:v5:";
    private static final RedisScript<Long> APPEND_HISTORY_SCRIPT = new DefaultRedisScript<>(
            """
            if redis.call('SET', KEYS[1], '1', 'PX', ARGV[1], 'NX') then
              redis.call('RPUSH', KEYS[2], ARGV[3])
              redis.call('PEXPIRE', KEYS[2], ARGV[2])
              return 1
            end
            return 0
            """,
            Long.class
    );

    private final ConversationRepository conversationRepository;
    private final SellerRepository sellerRepository;
    private final StringRedisTemplate redisTemplate;
    private final EvolutionApiService evolutionApiService;
    private final ObjectMapper objectMapper;

    @Value("${smarttijara.conversation.auto-release-minutes:5}")
    private int autoReleaseMinutes;

    @Transactional(readOnly = true)
    public Page<ConversationDTOs.ConversationSummary> list(UUID sellerId, String status, int page, int size) {
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), 100);
        PageRequest pageable = PageRequest.of(safePage, safeSize);

        Page<Conversation> conversations;
        if (!StringUtils.hasText(status) || MessageClassifier.ALL.equalsIgnoreCase(status)) {
            conversations = conversationRepository.findBySellerIdOrderByLastActivityDesc(sellerId, pageable);
        } else {
            conversations = conversationRepository.findBySellerIdAndStatusOrderByPriorityScoreDescLastActivityDesc(
                    sellerId,
                    MessageClassifier.normalizeStatus(status),
                    pageable
            );
        }

        return conversations.map(conversation -> ConversationDTOs.ConversationSummary.fromEntity(conversation, 0));
    }

    @Transactional(readOnly = true)
    public ConversationDTOs.ConversationCounts counts(UUID sellerId) {
        Map<String, Long> grouped = new HashMap<>();
        for (ConversationRepository.StatusCountProjection row : conversationRepository.countBySellerIdGroupByStatus(sellerId)) {
            grouped.merge(row.getStatus(), row.getCount(), Long::sum);
        }
        long requiresAttention = grouped.getOrDefault(MessageClassifier.REQUIRES_ATTENTION, 0L);
        long hotLead = grouped.getOrDefault(MessageClassifier.HOT_LEAD, 0L);
        long aiHandling = grouped.getOrDefault(MessageClassifier.AI_HANDLING, 0L);
        long humanTaken = grouped.getOrDefault(MessageClassifier.HUMAN_TAKEN, 0L);
        long resolved = grouped.getOrDefault(MessageClassifier.RESOLVED, 0L);
        long all = requiresAttention + hotLead + aiHandling + humanTaken + resolved;
        return new ConversationDTOs.ConversationCounts(all, requiresAttention, hotLead, aiHandling, humanTaken, resolved);
    }

    @Transactional(readOnly = true)
    public ConversationDTOs.ConversationDetail detail(UUID sellerId, UUID conversationId, String before, int limit) {
        Conversation conversation = findOwnedConversation(sellerId, conversationId);
        HistoryPage history = readHistory(conversation.getSellerId(), conversation.getCustomerPhone(), before, limit);
        List<ConversationDTOs.ChatMessage> messages = new ArrayList<>(history.messages());
        if (messages.isEmpty() && StringUtils.hasText(conversation.getLastMessage()) && !StringUtils.hasText(before)) {
            String role = normalizeRole(conversation.getLastMessageRole());
            String id = StringUtils.hasText(conversation.getLastMessageId())
                    ? conversation.getLastMessageId()
                    : UUID.randomUUID().toString();
            Instant timestamp = conversation.getLastActivity() != null ? conversation.getLastActivity() : conversation.getUpdatedAt();
            messages.add(new ConversationDTOs.ChatMessage(id, role, conversation.getLastMessage(), timestamp, null));
        }
        return new ConversationDTOs.ConversationDetail(
                ConversationDTOs.ConversationSummary.fromEntity(conversation, 0),
                messages,
                history.nextCursor()
        );
    }

    @Transactional
    public ConversationDTOs.ConversationSummary takeover(UUID sellerId, UUID conversationId) {
        Conversation conversation = findOwnedConversation(sellerId, conversationId);
        if (!MessageClassifier.HUMAN_TAKEN.equals(conversation.getStatus())) {
            conversation.setPreviousStatus(conversation.getStatus());
            conversation.setStatus(MessageClassifier.HUMAN_TAKEN);
            conversation.setLastActivity(Instant.now());
        }
        Conversation saved = conversationRepository.save(conversation);
        publish(saved);
        return ConversationDTOs.ConversationSummary.fromEntity(saved, 0);
    }

    @Transactional
    public ConversationDTOs.ConversationSummary sendMessage(UUID sellerId, UUID conversationId, String message, String clientSideCorrelationId) {
        if (!StringUtils.hasText(message)) {
            throw new IllegalArgumentException("Message must not be blank.");
        }

        Conversation conversation = findOwnedConversation(sellerId, conversationId);
        if (!MessageClassifier.HUMAN_TAKEN.equals(conversation.getStatus())) {
            throw new IllegalArgumentException("Conversation must be taken over before sending a manual reply.");
        }

        requireWhatsAppAvailable(sellerId);

        String customerMessage = CustomerMessageSanitizer.forCustomer(message.trim());
        evolutionApiService.sendTextMessage(sellerId, toRemoteJid(conversation.getCustomerPhone()), customerMessage);
        String messageId = appendHistory(
                conversation.getSellerId(),
                conversation.getCustomerPhone(),
                "HUMAN",
                customerMessage,
                null,
                null,
                conversation.getId(),
                clientSideCorrelationId
        );

        conversation.setLastMessage(customerMessage);
        conversation.setLastMessageRole("HUMAN");
        conversation.setLastMessageId(messageId);
        conversation.setLastActivity(Instant.now());
        Conversation saved = conversationRepository.save(conversation);
        publish(saved);
        return ConversationDTOs.ConversationSummary.fromEntity(saved, 0);
    }

    @Transactional
    public ConversationDTOs.ConversationSummary recordAiReply(UUID sellerId, String customerPhone, String agentReply) {
        String phone = normalizePhone(customerPhone);
        Conversation conversation = conversationRepository
                .findBySellerIdAndCustomerPhone(sellerId, phone)
                .orElseThrow(() -> new IllegalArgumentException("Conversation not found for AI reply."));

        String messageId = appendHistory(conversation.getSellerId(), phone, "AI", agentReply, null, null, conversation.getId());
        conversation.setLastMessage(agentReply);
        conversation.setLastMessageRole("AI");
        conversation.setLastMessageId(messageId);
        conversation.setLastActivity(Instant.now());
        Conversation saved = conversationRepository.save(conversation);
        publish(saved);
        return ConversationDTOs.ConversationSummary.fromEntity(saved, 0);
    }

    @Transactional
    public ConversationDTOs.ConversationSummary escalateToRequiresAttention(
            UUID sellerId,
            String customerPhone,
            @Nullable String reason
    ) {
        if (!StringUtils.hasText(customerPhone)) {
            throw new IllegalArgumentException("Customer phone is required.");
        }

        String phone = normalizePhone(customerPhone);
        Instant now = Instant.now();
        Conversation conversation = conversationRepository
                .findBySellerIdAndCustomerPhone(sellerId, phone)
                .orElseGet(() -> {
                    ensureSellerExists(sellerId);
                    Conversation created = new Conversation();
                    created.setSellerId(sellerId);
                    created.setCustomerPhone(phone);
                    created.setPriorityScore(0);
                    return created;
                });

        if (!MessageClassifier.REQUIRES_ATTENTION.equals(conversation.getStatus())) {
            conversation.setPreviousStatus(conversation.getStatus());
        }
        conversation.setStatus(MessageClassifier.REQUIRES_ATTENTION);
        conversation.setPriorityScore(Math.max(
                safePriority(conversation.getPriorityScore()),
                MessageClassifier.priorityDelta(MessageClassifier.REQUIRES_ATTENTION)
        ));
        conversation.setLastMessage(TERMINAL_FAILURE_LAST_MESSAGE);
        conversation.setLastMessageRole("AI");
        conversation.setLastActivity(now);

        Conversation saved = persistConversation(conversation);
        publish(saved);
        log.warn("Conversation escalated to REQUIRES_ATTENTION sellerId={} phone={} reason={}",
                sellerId, phone, LogSanitizer.sanitize(reason));
        return ConversationDTOs.ConversationSummary.fromEntity(saved, 0);
    }

    @Transactional
    public ConversationDTOs.ConversationSummary recordMerchantReply(UUID sellerId, String customerPhone, String merchantReply) {
        if (!StringUtils.hasText(merchantReply)) {
            throw new IllegalArgumentException("Merchant reply must not be blank.");
        }

        String phone = normalizePhone(customerPhone);
        String trimmedReply = merchantReply.trim();
        Instant now = Instant.now();
        Conversation conversation = conversationRepository
                .findBySellerIdAndCustomerPhone(sellerId, phone)
                .orElseGet(() -> {
                    ensureSellerExists(sellerId);
                    Conversation created = new Conversation();
                    created.setSellerId(sellerId);
                    created.setCustomerPhone(phone);
                    created.setPriorityScore(0);
                    created.setStatus(MessageClassifier.HUMAN_TAKEN);
                    created.setLastActivity(now);
                    return created;
                });

        if (isSameLastMessage(conversation, "HUMAN", trimmedReply)) {
            log.debug("Skipping duplicate merchant reply sellerId={} phone={}", sellerId, phone);
            return ConversationDTOs.ConversationSummary.fromEntity(conversation, 0);
        }

        String messageId = appendHistory(conversation.getSellerId(), phone, "HUMAN", trimmedReply, null, null, conversation.getId());
        conversation.setLastMessage(trimmedReply);
        conversation.setLastMessageRole("HUMAN");
        conversation.setLastMessageId(messageId);
        conversation.setStatus(MessageClassifier.HUMAN_TAKEN);
        conversation.setLastActivity(now);
        Conversation saved = persistConversation(conversation);
        publish(saved);
        return ConversationDTOs.ConversationSummary.fromEntity(saved, 0);
    }

    @Transactional
    public ConversationDTOs.ConversationSummary release(UUID sellerId, UUID conversationId) {
        Conversation conversation = findOwnedConversation(sellerId, conversationId);
        if (MessageClassifier.HUMAN_TAKEN.equals(conversation.getStatus())) {
            String previousStatus = conversation.getPreviousStatus();
            if (previousStatus == null) {
                previousStatus = redisTemplate.opsForValue().get(previousStatusKey(conversationId));
            }
            conversation.setStatus(resolveReleaseStatus(
                    previousStatus,
                    conversation.getLastMessageRole(),
                    conversation.getLastMessage()
            ));
            conversation.setPreviousStatus(null);
            conversation.setLastActivity(Instant.now());
            redisTemplate.delete(previousStatusKey(conversationId));
        }

        Conversation saved = conversationRepository.save(conversation);
        publish(saved);
        return ConversationDTOs.ConversationSummary.fromEntity(saved, 0);
    }

    @Transactional
    @CacheEvict(value = "dashboard", key = "#sellerId")
    public ConversationDTOs.ConversationSummary resolve(UUID sellerId, UUID conversationId) {
        Conversation conversation = findOwnedConversation(sellerId, conversationId);
        if (!MessageClassifier.RESOLVED.equals(conversation.getStatus())) {
            conversation.setPreviousStatus(null);
            conversation.setStatus(MessageClassifier.RESOLVED);
            conversation.setPriorityScore(0);
            conversation.setLastActivity(Instant.now());
        }

        Conversation saved = conversationRepository.save(conversation);
        publish(saved);
        return ConversationDTOs.ConversationSummary.fromEntity(saved, 0);
    }

    @Transactional
    @CacheEvict(value = "dashboard", key = "#sellerId")
    public void reopenIfResolved(UUID sellerId, String customerPhone, String newStatus, String lastMessage, String messageId) {
        String phone = normalizePhone(customerPhone);
        conversationRepository.findBySellerIdAndCustomerPhone(sellerId, phone)
                .ifPresent(conversation -> {
                    if (MessageClassifier.RESOLVED.equals(conversation.getStatus())) {
                        String targetStatus = MessageClassifier.normalizeStatus(newStatus);
                        if (MessageClassifier.RESOLVED.equals(targetStatus) || MessageClassifier.HUMAN_TAKEN.equals(targetStatus)) {
                            targetStatus = MessageClassifier.AI_HANDLING;
                        }
                        conversation.setPreviousStatus(null);
                        conversation.setStatus(targetStatus);
                        conversation.setPriorityScore(MessageClassifier.priorityDelta(targetStatus));
                        if (StringUtils.hasText(lastMessage)) {
                            conversation.setLastMessage(lastMessage.trim());
                        }
                        conversation.setLastMessageRole("CUSTOMER");
                        if (StringUtils.hasText(messageId)) {
                            conversation.setLastMessageId(messageId);
                        }
                        conversation.setLastActivity(Instant.now());

                        Conversation saved = conversationRepository.save(conversation);
                        publish(saved);
                        log.info("Reopened resolved conversation id={} sellerId={} phone={} status={}",
                                saved.getId(), sellerId, phone, saved.getStatus());
                    }
                });
    }

    @Transactional
    public ConversationDTOs.ConversationSummary createCustomer(UUID sellerId, String name, String rawPhone) {
        if (!StringUtils.hasText(rawPhone)) {
            throw new IllegalArgumentException("Phone is required.");
        }

        String phone = normalizePhone(rawPhone.trim());
        if (phone.length() < 8 || phone.length() > 15) {
            throw new IllegalArgumentException("Phone must be 8-15 digits after normalization.");
        }

        Conversation conversation = conversationRepository
                .findBySellerIdAndCustomerPhone(sellerId, phone)
                .orElseGet(() -> {
                    ensureSellerExists(sellerId);
                    Conversation created = new Conversation();
                    created.setSellerId(sellerId);
                    created.setCustomerPhone(phone);
                    created.setPriorityScore(0);
                    created.setStatus(MessageClassifier.AI_HANDLING);
                    created.setLastActivity(Instant.now());
                    return created;
                });

        if (StringUtils.hasText(name)) {
            conversation.setCustomerName(truncate(name.trim(), 100));
        }

        Conversation saved = persistConversation(conversation);
        publish(saved);
        return ConversationDTOs.ConversationSummary.fromEntity(saved, 0);
    }

    @Transactional
    public ConversationDTOs.ConversationSummary upsert(
            UUID sellerId,
            String customerPhone,
            String customerName,
            String lastMessage,
            String lastMessageRole,
            String status,
            int priorityDelta,
            Boolean recordHistory
    ) {
        return upsert(sellerId, customerPhone, customerName, lastMessage, lastMessageRole, status, priorityDelta, recordHistory, null, null);
    }

    @Transactional
    public ConversationDTOs.ConversationSummary upsert(
            UUID sellerId,
            String customerPhone,
            String customerName,
            String lastMessage,
            String lastMessageRole,
            String status,
            int priorityDelta,
            Boolean recordHistory,
            String messageId,
            Instant createdAt
    ) {
        if (!StringUtils.hasText(customerPhone)) {
            throw new IllegalArgumentException("Customer phone is required.");
        }

        String phone = normalizePhone(customerPhone);
        String normalizedStatus = MessageClassifier.normalizeStatus(status);
        Instant now = Instant.now();
        Conversation conversation = conversationRepository
                .findBySellerIdAndCustomerPhone(sellerId, phone)
                .orElseGet(() -> {
                    ensureSellerExists(sellerId);
                    Conversation created = new Conversation();
                    created.setSellerId(sellerId);
                    created.setCustomerPhone(phone);
                    created.setPriorityScore(0);
                    created.setStatus(MessageClassifier.AI_HANDLING);
                    return created;
                });

        if (StringUtils.hasText(customerName)) {
            conversation.setCustomerName(truncate(customerName.trim(), 100));
        }
        if (StringUtils.hasText(lastMessage)) {
            conversation.setLastMessage(lastMessage.trim());
        }
        if (StringUtils.hasText(lastMessageRole)) {
            conversation.setLastMessageRole(lastMessageRole.trim().toUpperCase());
        }

        if (StringUtils.hasText(lastMessage) && StringUtils.hasText(lastMessageRole)) {
            if (!Boolean.FALSE.equals(recordHistory)) {
                String msgId = appendHistory(
                        conversation.getSellerId(),
                        phone,
                        lastMessageRole.trim().toUpperCase(),
                        lastMessage.trim(),
                        messageId,
                        createdAt,
                        conversation.getId()
                );
                conversation.setLastMessageId(msgId);
            } else if (StringUtils.hasText(messageId)) {
                conversation.setLastMessageId(messageId);
            }
        }

        if (!MessageClassifier.HUMAN_TAKEN.equals(conversation.getStatus())) {
            if (MessageClassifier.REQUIRES_ATTENTION.equals(conversation.getStatus())) {
                // Keep REQUIRES_ATTENTION unless explicitly handled
            } else if (MessageClassifier.HOT_LEAD.equals(conversation.getStatus())) {
                if (MessageClassifier.REQUIRES_ATTENTION.equals(normalizedStatus)) {
                    conversation.setStatus(MessageClassifier.REQUIRES_ATTENTION);
                }
                // Monotonic transition: prevent downgrading HOT_LEAD to AI_HANDLING
            } else {
                conversation.setStatus(normalizedStatus);
            }
        }
        conversation.setPriorityScore(Math.max(0, safePriority(conversation.getPriorityScore()) + priorityDelta));
        conversation.setLastActivity(now);

        Conversation saved = persistConversation(conversation);
        publish(saved);
        return ConversationDTOs.ConversationSummary.fromEntity(saved, 0);
    }

    @Scheduled(fixedRateString = "${smarttijara.conversation.auto-release-interval-ms:60000}")
    public void autoReleaseStuckConversations() {
        Instant cutoff = Instant.now().minus(autoReleaseMinutes, ChronoUnit.MINUTES);
        List<Conversation> stuck = conversationRepository.findStuckHumanTakenConversations(cutoff);
        if (stuck.isEmpty()) {
            return;
        }

        log.info("Auto-releasing {} stuck HUMAN_TAKEN conversations (cutoff={})", stuck.size(), cutoff);
        for (Conversation conversation : stuck) {
            try {
                String previousStatus = conversation.getPreviousStatus();
                conversation.setStatus(previousStatus != null ? previousStatus : MessageClassifier.AI_HANDLING);
                conversation.setPreviousStatus(null);
                conversation.setLastActivity(Instant.now());
                conversationRepository.save(conversation);
                publish(conversation);
                log.info("Auto-released conversation id={} sellerId={} restoredStatus={}",
                        conversation.getId(), conversation.getSellerId(), conversation.getStatus());
            } catch (Exception exception) {
                log.warn("Failed to auto-release conversation id={} error={}",
                        conversation.getId(), exception.getMessage());
            }
        }
    }

    private Conversation findOwnedConversation(UUID sellerId, UUID conversationId) {
        return conversationRepository.findBySellerIdAndId(sellerId, conversationId)
                .orElseThrow(() -> new IllegalArgumentException("Conversation not found."));
    }

    public void requireWhatsAppAvailable(UUID sellerId) {
        if (!sellerRepository.findById(sellerId)
                .map(seller -> seller.getWhatsAppStatus() == AuthDTOs.WhatsAppProvisioningStatus.READY)
                .orElse(false)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "WHATSAPP_UNAVAILABLE");
        }
    }

    private HistoryPage readHistory(UUID sellerId, String customerPhone, String before, int requestedLimit) {
        int limit = requestedLimit > 0 ? Math.min(requestedLimit, MAX_HISTORY_LIMIT) : DEFAULT_HISTORY_LIMIT;
        String phone = normalizePhone(customerPhone);
        String key = historyKey(sellerId, phone);
        Long size = redisTemplate.opsForList().size(key);
        long total = size != null ? size : 0L;
        if (total == 0L) {
            return new HistoryPage(List.of(), null);
        }

        long endExclusive = parseCursor(before, total);
        long start = Math.max(0L, endExclusive - limit);
        long end = endExclusive - 1L;
        if (end < start) {
            return new HistoryPage(List.of(), null);
        }

        List<String> rawEntries = redisTemplate.opsForList().range(key, start, end);
        List<ConversationDTOs.ChatMessage> messages = new ArrayList<>();
        Set<String> seenMessageIds = new HashSet<>();
        if (rawEntries != null) {
            for (String rawEntry : rawEntries) {
                toChatMessage(rawEntry).ifPresent(message -> {
                    if (!isRecentDuplicate(seenMessageIds, message)) {
                        messages.add(message);
                    }
                });
            }
        }

        String nextCursor = start > 0L ? Long.toString(start) : null;
        return new HistoryPage(messages, nextCursor);
    }

    private java.util.Optional<ConversationDTOs.ChatMessage> toChatMessage(String rawEntry) {
        if (!StringUtils.hasText(rawEntry)) {
            return java.util.Optional.empty();
        }

        try {
            JsonNode node = objectMapper.readTree(rawEntry);
            String content = node.path("content").asText("");
            if (!StringUtils.hasText(content)) {
                return java.util.Optional.empty();
            }
            String rawRole = node.path("role").asText("");
            String id = firstText(node, "messageId", "id");
            if (!StringUtils.hasText(id)) {
                id = UUID.randomUUID().toString();
            }
            String role = normalizeRole(rawRole);
            Instant createdAt = parseInstant(node.path("createdAt").asText(null));
            return java.util.Optional.of(new ConversationDTOs.ChatMessage(id, role, content, createdAt, null));
        } catch (Exception exception) {
            return java.util.Optional.of(new ConversationDTOs.ChatMessage(UUID.randomUUID().toString(), "AI", rawEntry, null, null));
        }
    }

    public String appendHistory(UUID sellerId, String customerPhone, String role, String content, String messageId, Instant createdAt) {
        return appendHistory(sellerId, customerPhone, role, content, messageId, createdAt, null, null);
    }

    String appendHistory(
            UUID sellerId,
            String customerPhone,
            String role,
            String content,
            String messageId,
            Instant createdAt,
            @Nullable UUID conversationId
    ) {
        return appendHistory(sellerId, customerPhone, role, content, messageId, createdAt, conversationId, null);
    }

    String appendHistory(
            UUID sellerId,
            String customerPhone,
            String role,
            String content,
            String messageId,
            Instant createdAt,
            @Nullable UUID conversationId,
            String clientSideCorrelationId
    ) {
        String phone = normalizePhone(customerPhone);
        String id = StringUtils.hasText(messageId) ? messageId.trim() : UUID.randomUUID().toString();
        String normalizedRole = normalizeRole(role);
        Instant created = createdAt != null ? createdAt : Instant.now();
        String historyKey = historyKey(sellerId, phone);
        String messageIdKey = historyMessageIdKey(sellerId, phone, id);
        boolean appended;
        try {
            String payload = objectMapper.writeValueAsString(Map.of(
                    "id", id,
                    "messageId", id,
                    "role", normalizedRole,
                    "content", content,
                    "createdAt", created.toString()
            ));
            Long result = redisTemplate.execute(
                    APPEND_HISTORY_SCRIPT,
                    List.of(messageIdKey, historyKey),
                    Long.toString(IDEMPOTENCY_KEY_TTL.toMillis()),
                    Long.toString(HISTORY_LIST_TTL.toMillis()),
                    payload
            );
            appended = Long.valueOf(1L).equals(result);
        } catch (Exception exception) {
            log.warn("Could not append conversation history sellerId={} phone={} error={}",
                    sellerId, phone, exception.getMessage());
            return id;
        }

        if (!appended) {
            log.debug("Skipping duplicate conversation message sellerId={} phone={} messageId={}",
                    sellerId, phone, id);
            return id;
        }

        RealtimeDiagnostics.mark("history_persisted_at", sellerId, id);

        publishMessage(sellerId, phone, conversationId, id, normalizedRole, content, created, clientSideCorrelationId);
        return id;
    }

    private void publishMessage(
            UUID sellerId,
            String phone,
            @Nullable UUID conversationId,
            String id,
            String role,
            String content,
            Instant createdAt,
            String clientSideCorrelationId
    ) {
        runAfterCommit(() -> doPublishMessage(sellerId, phone, conversationId, id, role, content, createdAt, clientSideCorrelationId));
    }

    private void doPublishMessage(
            UUID sellerId,
            String phone,
            @Nullable UUID conversationId,
            String id,
            String role,
            String content,
            Instant createdAt,
            String clientSideCorrelationId
    ) {
        try {
            if (conversationId != null) {
                doPublishMessageForConversation(sellerId, phone, conversationId, id, role, content, createdAt, clientSideCorrelationId);
                return;
            }

            conversationRepository.findBySellerIdAndCustomerPhone(sellerId, phone)
                    .map(Conversation::getId)
                    .ifPresent(foundConversationId ->
                            doPublishMessageForConversation(sellerId, phone, foundConversationId, id, role, content, createdAt, clientSideCorrelationId));
        } catch (Exception e) {
            log.warn("Failed to resolve conversation for publish message event sellerId={} phone={} error={}", sellerId, phone, e.getMessage());
        }
    }

    private void doPublishMessageForConversation(
            UUID sellerId,
            String phone,
            UUID conversationId,
            String id,
            String role,
            String content,
            Instant createdAt,
            String clientSideCorrelationId
    ) {
        try {
            RealtimeDiagnostics.mark("persisted_at", sellerId, id);
            Map<String, Object> messagePayload = Map.of(
                    "conversationId", conversationId,
                    "message", new ConversationDTOs.ChatMessage(id, normalizeRole(role), content, createdAt, clientSideCorrelationId)
            );
            String json = objectMapper.writeValueAsString(messagePayload);
            Map<String, String> event = new HashMap<>();
            event.put("event", "message");
            event.put("data", json);
            event.put("payload", json);

            String streamKey = STREAM_KEY_PREFIX + sellerId;
            RecordId recordId = redisTemplate.opsForStream().add(streamKey, event);
            try {
                redisTemplate.opsForStream().trim(streamKey, 1_000L, true);
            } catch (Exception exception) {
                log.warn("Could not trim inbox stream messageId={} streamKey={} error={}",
                        id, streamKey, exception.getMessage());
            }
            RealtimeDiagnostics.mark("event_published_at", sellerId, id);
            Map<String, String> pubSubEvent = new HashMap<>(event);
            if (recordId != null) pubSubEvent.put("id", recordId.getValue());
            redisTemplate.convertAndSend(PUB_CHANNEL_PREFIX + sellerId, objectMapper.writeValueAsString(pubSubEvent));
        } catch (Exception e) {
            log.warn("Failed to publish message event for sellerId={} phone={}", sellerId, phone, e);
        }
    }

    private String appendHistory(UUID sellerId, String customerPhone, String role, String content) {
        return appendHistory(sellerId, customerPhone, role, content, null, null);
    }

    private static boolean isSameLastMessage(Conversation conversation, String role, String content) {
        return StringUtils.hasText(content)
                && StringUtils.hasText(conversation.getLastMessage())
                && StringUtils.hasText(conversation.getLastMessageRole())
                && role.equalsIgnoreCase(conversation.getLastMessageRole().trim())
                && content.trim().equals(conversation.getLastMessage().trim());
    }

    private static boolean isRecentDuplicate(
            Set<String> seenMessageIds,
            ConversationDTOs.ChatMessage candidate
    ) {
        String messageId = normalizeMessageId(candidate.id());
        if (!StringUtils.hasText(messageId)) {
            return false;
        }
        return !seenMessageIds.add(messageId);
    }

    private static String normalizeMessageId(String messageId) {
        return StringUtils.hasText(messageId) ? messageId.trim() : null;
    }

    private static String firstText(JsonNode node, String... fieldNames) {
        for (String fieldName : fieldNames) {
            String value = node.path(fieldName).asText(null);
            if (StringUtils.hasText(value)) {
                return value.trim();
            }
        }
        return null;
    }

    private static String normalizeMessageContent(String content) {
        return content == null ? "" : content.strip().replaceAll("\\s+", " ");
    }

    private void publish(Conversation conversation) {
        runAfterCommit(() -> doPublish(conversation));
    }

    private void runAfterCommit(Runnable publisher) {
        if (TransactionSynchronizationManager.isActualTransactionActive()
                && TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    publisher.run();
                }
            });
        } else {
            publisher.run();
        }
    }

    private void doPublish(Conversation conversation) {
        RealtimeDiagnostics.mark("conversation_committed_at", conversation.getSellerId(), conversation.getLastMessageId());
        invalidateDashboardOverviewCache(conversation.getSellerId());

        String streamKey = STREAM_KEY_PREFIX + conversation.getSellerId();
        RecordId recordId;
        try {
            ConversationDTOs.ConversationSummary summary = ConversationDTOs.ConversationSummary.fromEntity(conversation, 0);
            String summaryJson = objectMapper.writeValueAsString(summary);
            Map<String, String> event = new HashMap<>();
            event.put("event", "conversation");
            event.put("data", summaryJson);
            event.put("type", "conversation.updated");
            event.put("payload", summaryJson);
            recordId = redisTemplate.opsForStream().add(streamKey, event);
            try {
                redisTemplate.opsForStream().trim(streamKey, 1_000L, true);
            } catch (Exception exception) {
                log.warn("Could not trim inbox stream conversationId={} streamKey={} error={}",
                        conversation.getId(), streamKey, exception.getMessage());
            }
            String id = recordId != null ? recordId.getValue() : "";
            if (recordId == null) {
                log.warn("Redis Stream returned null RecordId for conversationId={} streamKey={}",
                        conversation.getId(), streamKey);
                return;
            }
            log.info("Successfully published conversationId={} (status={}, lastMessageRole={}) to inbox stream",
                    conversation.getId(), conversation.getStatus(), conversation.getLastMessageRole());

            Map<String, String> pubSubEvent = new HashMap<>(event);
            pubSubEvent.put("id", id);
            try {
                RealtimeDiagnostics.mark("summary_published_at", conversation.getSellerId(), conversation.getLastMessageId());
                redisTemplate.convertAndSend(PUB_CHANNEL_PREFIX + conversation.getSellerId(),
                        objectMapper.writeValueAsString(pubSubEvent));
            } catch (Exception exception) {
                log.warn("Could not publish inbox Pub/Sub event conversationId={} error={}",
                        conversation.getId(), exception.getMessage());
            }
        } catch (Exception exception) {
            log.error("Could not publish inbox stream event conversationId={} error={}",
                    conversation.getId(), exception.getMessage(), exception);
        }
    }

    private void invalidateDashboardOverviewCache(UUID sellerId) {
        try {
            redisTemplate.delete(DASHBOARD_OVERVIEW_CACHE_KEY_PREFIX + sellerId);
        } catch (Exception exception) {
            log.warn("Could not invalidate dashboard overview cache sellerId={} error={}",
                    sellerId, exception.getMessage());
        }
    }

    private static long parseCursor(String before, long total) {
        if (!StringUtils.hasText(before)) {
            return total;
        }
        try {
            long parsed = Long.parseLong(before);
            return Math.max(0L, Math.min(parsed, total));
        } catch (NumberFormatException exception) {
            return total;
        }
    }

    private static Instant parseInstant(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        try {
            return Instant.parse(value);
        } catch (Exception exception) {
            return null;
        }
    }

    private static String normalizeRole(String role) {
        if (!StringUtils.hasText(role)) {
            return "AI";
        }
        return switch (role.trim().toLowerCase()) {
            case "user", "customer" -> "CUSTOMER";
            case "human", "merchant", "seller" -> "HUMAN";
            default -> "AI";
        };
    }

    static String resolveReleaseStatus(String previousStatus, String lastMessageRole, String lastMessage) {
        if ("HUMAN".equalsIgnoreCase(StringUtils.trimWhitespace(lastMessageRole))) {
            return MessageClassifier.AI_HANDLING;
        }
        if (!MessageClassifier.isKnownStatus(previousStatus) || MessageClassifier.HUMAN_TAKEN.equals(previousStatus)) {
            return MessageClassifier.classify(lastMessage);
        }
        return MessageClassifier.normalizeStatus(previousStatus);
    }

    private static String historyKey(UUID sellerId, String customerPhone) {
        return "session:" + secureSessionKey(sellerId, customerPhone);
    }

    private static String historyMessageIdKey(UUID sellerId, String customerPhone, String messageId) {
        return "smarttijara:conversation:history-message:"
                + secureSessionKey(sellerId, customerPhone)
                + ":"
                + sha256Hex(messageId);
    }

    private static String secureSessionKey(UUID sellerId, String customerPhone) {
        return sha256Hex(sellerId + "||" + customerPhone);
    }

    private static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is not available.", exception);
        }
    }

    private static String toRemoteJid(String customerPhone) {
        return customerPhone.contains("@") ? customerPhone : customerPhone + "@s.whatsapp.net";
    }

    private static int safePriority(Integer priorityScore) {
        return priorityScore != null ? priorityScore : 0;
    }

    private static String normalizePhone(String rawPhone) {
        return PhoneNormalizer.normalizeMoroccan(rawPhone);
    }

    private static final String SELLER_PHONE_UNIQUE_CONSTRAINT = "uq_conversations_seller_customer_phone";

    /**
     * Persists a conversation and, on concurrent insert for the same seller + phone,
     * loads the existing row and applies the pending state (UPDATE instead of duplicate INSERT).
     */
    private Conversation persistConversation(Conversation conversation) {
        // FK guard: prevent INSERT with non-existent seller_id (e.g., after abandoned account cleanup).
        // New conversations have no ID yet; existing ones already passed FK validation on their original INSERT.
        if (conversation.getId() == null) {
            ensureSellerExists(conversation.getSellerId());
        }
        try {
            return conversationRepository.save(conversation);
        } catch (DataIntegrityViolationException exception) {
            if (!isSellerCustomerPhoneConflict(exception)) {
                throw exception;
            }
            log.warn("Concurrent insert for sellerId={} phone={}, merging into existing conversation",
                    conversation.getSellerId(), conversation.getCustomerPhone());
            return conversationRepository
                    .findBySellerIdAndCustomerPhone(conversation.getSellerId(), conversation.getCustomerPhone())
                    .map(existing -> {
                        copyConversationState(conversation, existing);
                        return conversationRepository.save(existing);
                    })
                    .orElseThrow(() -> exception);
        }
    }

    private static boolean isSellerCustomerPhoneConflict(DataIntegrityViolationException exception) {
        Throwable cause = exception.getMostSpecificCause();
        if (cause instanceof ConstraintViolationException constraintViolation) {
            String constraintName = constraintViolation.getConstraintName();
            return constraintName != null && constraintName.contains(SELLER_PHONE_UNIQUE_CONSTRAINT);
        }
        String message = exception.getMessage();
        return message != null && message.contains(SELLER_PHONE_UNIQUE_CONSTRAINT);
    }

    private void ensureSellerExists(UUID sellerId) {
        if (!sellerRepository.existsById(sellerId)) {
            log.warn("Cannot create conversation: seller was deleted (likely by abandoned account cleanup) sellerId={}", sellerId);
            throw new SellerDeletedException(sellerId);
        }
    }

    private static void copyConversationState(Conversation source, Conversation target) {
        if (source.getCustomerName() != null) {
            target.setCustomerName(source.getCustomerName());
        }
        if (source.getLastMessage() != null) {
            target.setLastMessage(source.getLastMessage());
        }
        if (source.getLastMessageRole() != null) {
            target.setLastMessageRole(source.getLastMessageRole());
        }
        if (source.getLastMessageId() != null) {
            target.setLastMessageId(source.getLastMessageId());
        }
        if (source.getStatus() != null) {
            target.setStatus(source.getStatus());
        }
        if (source.getPriorityScore() != null) {
            target.setPriorityScore(source.getPriorityScore());
        }
        if (source.getLastActivity() != null) {
            target.setLastActivity(source.getLastActivity());
        }
        if (source.getPreviousStatus() != null) {
            target.setPreviousStatus(source.getPreviousStatus());
        }
    }

    @Transactional(readOnly = true)
    public Page<ConversationDTOs.ConversationSummary> listCustomers(UUID sellerId, int page, int size) {
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), 100);
        PageRequest pageable = PageRequest.of(safePage, safeSize);
        Page<Conversation> conversations = conversationRepository.findBySellerIdOrderByLastActivityDesc(sellerId, pageable);
        return conversations.map(c -> ConversationDTOs.ConversationSummary.fromEntity(c, 0));
    }

    @Transactional(readOnly = true)
    public ConversationDTOs.ConversationSummary getCustomer(UUID sellerId, UUID customerId) {
        Conversation conversation = conversationRepository.findBySellerIdAndId(sellerId, customerId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Customer not found."));
        return ConversationDTOs.ConversationSummary.fromEntity(conversation, 0);
    }

    @Transactional
    public ConversationDTOs.ConversationSummary updateCustomer(UUID sellerId, UUID id, String name, String rawPhone) {
        Conversation conversation = conversationRepository.findBySellerIdAndId(sellerId, id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Customer not found."));

        if (name != null) {
            conversation.setCustomerName(StringUtils.hasText(name) ? truncate(name.trim(), 100) : null);
        }

        if (rawPhone != null) {
            if (!StringUtils.hasText(rawPhone)) {
                throw new IllegalArgumentException("Phone must not be empty.");
            }
            String phone = normalizePhone(rawPhone.trim());
            if (phone.length() < 8 || phone.length() > 15) {
                throw new IllegalArgumentException("Phone must be 8-15 digits after normalization.");
            }
            java.util.Optional<Conversation> existing = conversationRepository.findBySellerIdAndCustomerPhone(sellerId, phone);
            if (existing.isPresent() && !existing.get().getId().equals(id)) {
                throw new IllegalArgumentException("Phone number already in use by another customer.");
            }
            conversation.setCustomerPhone(phone);
        }

        conversation.setLastActivity(Instant.now());
        Conversation saved = conversationRepository.save(conversation);
        publish(saved);
        return ConversationDTOs.ConversationSummary.fromEntity(saved, 0);
    }

    @Transactional
    public void deleteCustomer(UUID sellerId, UUID id) {
        Conversation conversation = conversationRepository.findBySellerIdAndId(sellerId, id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Customer not found."));
        conversationRepository.delete(conversation);

        String key = historyKey(sellerId, normalizePhone(conversation.getCustomerPhone()));
        redisTemplate.delete(key);
        runAfterCommit(() -> invalidateDashboardOverviewCache(sellerId));
    }

    private static String truncate(String value, int maxLength) {
        if (value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength);
    }

    private static String previousStatusKey(UUID conversationId) {
        return PREVIOUS_STATUS_KEY_PREFIX + conversationId;
    }

    private record HistoryPage(List<ConversationDTOs.ChatMessage> messages, String nextCursor) {
    }
}
