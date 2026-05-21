package com.smarttijara.conversation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.webhook.EvolutionApiService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.StringUtils;

@Slf4j
@Service
@RequiredArgsConstructor
public class ConversationService {

    private static final Duration HISTORY_TTL = Duration.ofHours(24);
    private static final int DEFAULT_HISTORY_LIMIT = 20;
    private static final int MAX_HISTORY_LIMIT = 50;
    private static final String PREVIOUS_STATUS_KEY_PREFIX = "smarttijara:conversation:previous-status:";

    private final ConversationRepository conversationRepository;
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
        return new ConversationDTOs.ConversationDetail(
                ConversationDTOs.ConversationSummary.fromEntity(conversation, 0),
                history.messages(),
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
    public ConversationDTOs.ConversationSummary sendMessage(UUID sellerId, UUID conversationId, String message) {
        if (!StringUtils.hasText(message)) {
            throw new IllegalArgumentException("Message must not be blank.");
        }

        Conversation conversation = findOwnedConversation(sellerId, conversationId);
        if (!MessageClassifier.HUMAN_TAKEN.equals(conversation.getStatus())) {
            throw new IllegalArgumentException("Conversation must be taken over before sending a manual reply.");
        }

        evolutionApiService.sendTextMessage(sellerId, toRemoteJid(conversation.getCustomerPhone()), message.trim());
        appendHistory(conversation.getSellerId(), conversation.getCustomerPhone(), "HUMAN", message.trim());

        conversation.setLastMessage(message.trim());
        conversation.setLastMessageRole("HUMAN");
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

        appendHistory(conversation.getSellerId(), phone, "AI", agentReply);
        conversation.setLastMessage(agentReply);
        conversation.setLastMessageRole("AI");
        conversation.setLastActivity(Instant.now());
        Conversation saved = conversationRepository.save(conversation);
        publish(saved);
        return ConversationDTOs.ConversationSummary.fromEntity(saved, 0);
    }

    @Transactional
    public ConversationDTOs.ConversationSummary recordMerchantReply(UUID sellerId, String customerPhone, String merchantReply) {
        if (!StringUtils.hasText(merchantReply)) {
            throw new IllegalArgumentException("Merchant reply must not be blank.");
        }

        String phone = normalizePhone(customerPhone);
        Instant now = Instant.now();
        Conversation conversation = conversationRepository
                .findBySellerIdAndCustomerPhone(sellerId, phone)
                .orElseGet(() -> {
                    Conversation created = new Conversation();
                    created.setSellerId(sellerId);
                    created.setCustomerPhone(phone);
                    created.setPriorityScore(0);
                    created.setStatus(MessageClassifier.HUMAN_TAKEN);
                    created.setLastActivity(now);
                    return created;
                });

        appendHistory(conversation.getSellerId(), phone, "HUMAN", merchantReply.trim());
        conversation.setLastMessage(merchantReply.trim());
        conversation.setLastMessageRole("HUMAN");
        conversation.setStatus(MessageClassifier.HUMAN_TAKEN);
        conversation.setLastActivity(now);
        Conversation saved = conversationRepository.save(conversation);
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
            if (!MessageClassifier.isKnownStatus(previousStatus) || MessageClassifier.HUMAN_TAKEN.equals(previousStatus)) {
                previousStatus = MessageClassifier.classify(conversation.getLastMessage());
            }
            conversation.setStatus(previousStatus);
            conversation.setPreviousStatus(null);
            conversation.setLastActivity(Instant.now());
            redisTemplate.delete(previousStatusKey(conversationId));
        }

        Conversation saved = conversationRepository.save(conversation);
        publish(saved);
        return ConversationDTOs.ConversationSummary.fromEntity(saved, 0);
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

        Conversation saved = conversationRepository.save(conversation);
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
            int priorityDelta
    ) {
        if (!StringUtils.hasText(customerPhone)) {
            throw new IllegalArgumentException("Customer phone is required.");
        }

        String normalizedStatus = MessageClassifier.normalizeStatus(status);
        Instant now = Instant.now();
        Conversation conversation = conversationRepository
                .findBySellerIdAndCustomerPhone(sellerId, customerPhone.trim())
                .orElseGet(() -> {
                    Conversation created = new Conversation();
                    created.setSellerId(sellerId);
                    created.setCustomerPhone(customerPhone.trim());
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
            appendHistory(conversation.getSellerId(), customerPhone.trim(), lastMessageRole.trim().toUpperCase(), lastMessage.trim());
        }

        if (!MessageClassifier.HUMAN_TAKEN.equals(conversation.getStatus())) {
            conversation.setStatus(normalizedStatus);
        }
        conversation.setPriorityScore(Math.max(0, safePriority(conversation.getPriorityScore()) + priorityDelta));
        conversation.setLastActivity(now);

        Conversation saved = conversationRepository.save(conversation);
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

    private HistoryPage readHistory(UUID sellerId, String customerPhone, String before, int requestedLimit) {
        int limit = requestedLimit > 0 ? Math.min(requestedLimit, MAX_HISTORY_LIMIT) : DEFAULT_HISTORY_LIMIT;
        String key = historyKey(sellerId, customerPhone);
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
        if (rawEntries != null) {
            for (String rawEntry : rawEntries) {
                toChatMessage(rawEntry).ifPresent(messages::add);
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
            String role = normalizeRole(node.path("role").asText(""));
            Instant createdAt = parseInstant(node.path("createdAt").asText(null));
            return java.util.Optional.of(new ConversationDTOs.ChatMessage(role, content, createdAt));
        } catch (Exception exception) {
            return java.util.Optional.of(new ConversationDTOs.ChatMessage("AI", rawEntry, null));
        }
    }

    private void appendHistory(UUID sellerId, String customerPhone, String role, String content) {
        try {
            String historyKey = historyKey(sellerId, customerPhone);
            String payload = objectMapper.writeValueAsString(Map.of(
                    "role", role,
                    "content", content,
                    "createdAt", Instant.now().toString()
            ));
            redisTemplate.opsForList().rightPush(historyKey, payload);
            redisTemplate.expire(historyKey, HISTORY_TTL);
        } catch (Exception exception) {
            log.warn("Could not append conversation history sellerId={} phone={} error={}",
                    sellerId, customerPhone, exception.getMessage());
        }
    }

    private void publish(Conversation conversation) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            log.info("Deferring publication of conversationId={} to after transaction commit", conversation.getId());
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    log.info("Transaction committed. Executing deferred publication for conversationId={}", conversation.getId());
                    doPublish(conversation);
                }
            });
        } else {
            log.info("No active transaction, publishing conversationId={} immediately", conversation.getId());
            doPublish(conversation);
        }
    }

    private void doPublish(Conversation conversation) {
        try {
            ConversationDTOs.ConversationSummary summary = ConversationDTOs.ConversationSummary.fromEntity(conversation, 0);
            String summaryJson = objectMapper.writeValueAsString(summary);
            Map<String, String> event = new HashMap<>();
            event.put("event", "conversation");
            event.put("data", summaryJson);
            event.put("type", "conversation.updated");
            event.put("payload", summaryJson);
            redisTemplate.opsForStream().add(ConversationSseBroker.streamKey(conversation.getSellerId()), event);
            log.info("Successfully published conversationId={} (status={}, lastMessageRole={}) to inbox stream",
                    conversation.getId(), conversation.getStatus(), conversation.getLastMessageRole());
        } catch (Exception exception) {
            log.error("Could not publish inbox stream event conversationId={} error={}",
                    conversation.getId(), exception.getMessage(), exception);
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
            case "human" -> "HUMAN";
            default -> "AI";
        };
    }

    private static String historyKey(UUID sellerId, String customerPhone) {
        return "session:" + secureSessionKey(sellerId, customerPhone);
    }

    private static String secureSessionKey(UUID sellerId, String customerPhone) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest((sellerId + "||" + customerPhone).getBytes(StandardCharsets.UTF_8));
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
        String digits = rawPhone.replaceAll("[^0-9]", "");
        if (digits.startsWith("0") && digits.length() >= 9) {
            digits = "212" + digits.substring(1);
        }
        return digits;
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
