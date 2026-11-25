package com.smarttijara.conversation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.conversation.ConversationCommands.ConversationCountsQuery;
import com.smarttijara.conversation.ConversationCommands.ConversationDetailQuery;
import com.smarttijara.conversation.ConversationCommands.ConversationListQuery;
import com.smarttijara.conversation.ConversationCommands.CustomerLookupQuery;
import com.smarttijara.conversation.ConversationCommands.CustomerPageQuery;
import com.smarttijara.conversation.ConversationCommands.SessionScope;
import com.smarttijara.instagram.InstagramSourceMetadata;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

/** Read-only queries for conversations, status counts, message histories, and customer profiles. */
@RequiredArgsConstructor
class ConversationReadService {
    private static final int DEFAULT_HISTORY_LIMIT = 20;
    private static final int MAX_HISTORY_LIMIT = 50;

    private final ConversationPersistenceGateway persistence;
    private final ObjectMapper objectMapper;

    private record HistoryPage(List<ConversationDTOs.ChatMessage> messages, String nextCursor) {}

    Page<ConversationDTOs.ConversationSummary> list(ConversationListQuery query) {
        validateChannelFilter(query.channel());
        PageRequest pageable = PageRequest.of(Math.max(query.page(), 0), Math.min(Math.max(query.size(), 1), 100));
        Page<Conversation> conversations = fetchConversationPage(query, pageable);
        return conversations.map(conversation -> ConversationDTOs.ConversationSummary.fromEntity(conversation, 0));
    }

    private Page<Conversation> fetchConversationPage(ConversationListQuery query, PageRequest pageable) {
        var repo = persistence.conversations();
        if (!StringUtils.hasText(query.status()) || MessageClassifier.ALL.equalsIgnoreCase(query.status())) {
            return query.channel() == null
                    ? repo.findBySellerIdOrderByLastActivityDesc(query.sellerId(), pageable)
                    : repo.findBySellerIdAndChannelOrderByLastActivityDescIdDesc(query.sellerId(), query.channel(), pageable);
        }
        String normalizedStatus = MessageClassifier.normalizeStatus(query.status());
        return query.channel() == null
                ? repo.findBySellerIdAndStatusOrderByPriorityScoreDescLastActivityDesc(query.sellerId(), normalizedStatus, pageable)
                : repo.findBySellerIdAndChannelAndStatusOrderByPriorityScoreDescLastActivityDescIdDesc(
                        query.sellerId(), query.channel(), normalizedStatus, pageable);
    }

    ConversationDTOs.ConversationCounts counts(ConversationCountsQuery query) {
        validateChannelFilter(query.channel());
        var repo = persistence.conversations();
        List<ConversationRepository.StatusCountProjection> rows = query.channel() == null
                ? repo.countBySellerIdGroupByStatus(query.sellerId())
                : repo.countBySellerIdAndChannelGroupByStatus(query.sellerId(), query.channel());
        Map<String, Long> grouped = new HashMap<>();
        for (ConversationRepository.StatusCountProjection row : rows) {
            grouped.merge(row.getStatus(), row.getCount(), Long::sum);
        }
        return toConversationCounts(grouped);
    }

    private static ConversationDTOs.ConversationCounts toConversationCounts(Map<String, Long> grouped) {
        long requiresAttention = grouped.getOrDefault(MessageClassifier.REQUIRES_ATTENTION, 0L);
        long hotLead = grouped.getOrDefault(MessageClassifier.HOT_LEAD, 0L);
        long aiHandling = grouped.getOrDefault(MessageClassifier.AI_HANDLING, 0L);
        long orderConfirmed = grouped.getOrDefault(MessageClassifier.ORDER_CONFIRMED, 0L);
        long humanTaken = grouped.getOrDefault(MessageClassifier.HUMAN_TAKEN, 0L);
        long resolved = grouped.getOrDefault(MessageClassifier.RESOLVED, 0L);
        long all = requiresAttention + hotLead + aiHandling + orderConfirmed + humanTaken + resolved;
        return new ConversationDTOs.ConversationCounts(
                all, requiresAttention, hotLead, aiHandling, humanTaken, resolved, orderConfirmed);
    }

    private static void validateChannelFilter(String channel) {
        if (channel == null) {
            return;
        }
        if (!"WHATSAPP".equals(channel) && !"INSTAGRAM".equals(channel)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "INVALID_CONVERSATION_CHANNEL");
        }
    }

    ConversationDTOs.ConversationDetail detail(ConversationDetailQuery query) {
        Conversation conversation = persistence.findOwnedConversation(query.sellerId(), query.conversationId());
        HistoryPage history = conversation.isInstagram()
                ? readProviderHistory(conversation, query)
                : readHistory(conversation, query);
        List<ConversationDTOs.ChatMessage> messages = new ArrayList<>(history.messages());
        if (!conversation.isInstagram()) {
            var media = persistence.adapters().media;
            if (media != null && !messages.isEmpty()) {
                messages = new ArrayList<>(media.enrichAll(conversation.getSellerId(), conversation.getId(), messages));
            }
        }
        if (shouldSynthesizeLastMessage(messages, conversation, query)) {
            messages.add(buildSyntheticLastMessage(conversation));
        }
        return new ConversationDTOs.ConversationDetail(
                ConversationDTOs.ConversationSummary.fromEntity(conversation, 0),
                messages,
                history.nextCursor());
    }

    private static boolean shouldSynthesizeLastMessage(
            List<ConversationDTOs.ChatMessage> messages, Conversation conversation, ConversationDetailQuery query) {
        if (!messages.isEmpty() || StringUtils.hasText(query.before())) {
            return false;
        }
        return StringUtils.hasText(conversation.getLastMessage());
    }

    private static ConversationDTOs.ChatMessage buildSyntheticLastMessage(Conversation conversation) {
        String role = ConversationCommands.normalizeRole(conversation.getLastMessageRole());
        String id = StringUtils.hasText(conversation.getLastMessageId())
                ? conversation.getLastMessageId()
                : UUID.randomUUID().toString();
        Instant timestamp = conversation.getLastActivity() != null ? conversation.getLastActivity() : conversation.getUpdatedAt();
        if (conversation.isInstagram() && "CUSTOMER".equals(role)) {
            var sourceMetadata = InstagramSourceMetadata.fromStored(null, null, null, conversation.getLastMessage());
            String displayed = InstagramSourceMetadata.LEGACY_ATTACHMENT_PLACEHOLDER.equals(conversation.getLastMessage())
                    ? sourceMetadata.displayLabel()
                    : conversation.getLastMessage();
            return new ConversationDTOs.ChatMessage(id, role, displayed, timestamp, null, null, null, null,
                    sourceMetadata.kind().name(), sourceMetadata.subtype().name(), sourceMetadata.attachmentCount(), null, null);
        }
        return new ConversationDTOs.ChatMessage(id, role, conversation.getLastMessage(), timestamp, null,
                null, null, null, null, null, null, null, null);
    }

    private HistoryPage readHistory(Conversation conversation, ConversationDetailQuery query) {
        int limit = query.limit() > 0 ? Math.min(query.limit(), MAX_HISTORY_LIMIT) : DEFAULT_HISTORY_LIMIT;
        String key = ConversationCommands.historyKey(new SessionScope(
                conversation.getSellerId(), ConversationCommands.normalizePhone(conversation.getCustomerPhone())));
        Long size = persistence.redis().opsForList().size(key);
        long total = size != null ? size : 0L;
        if (total == 0L) {
            return new HistoryPage(List.of(), null);
        }
        long endExclusive = ConversationCommands.parseCursor(query, total);
        long start = Math.max(0L, endExclusive - limit);
        if (endExclusive - 1L < start) {
            return new HistoryPage(List.of(), null);
        }
        List<String> rawEntries = persistence.redis().opsForList().range(key, start, endExclusive - 1L);
        List<ConversationDTOs.ChatMessage> messages = parseDeduplicatedEntries(rawEntries);
        return new HistoryPage(messages, start > 0L ? Long.toString(start) : null);
    }

    private List<ConversationDTOs.ChatMessage> parseDeduplicatedEntries(List<String> rawEntries) {
        List<ConversationDTOs.ChatMessage> messages = new ArrayList<>();
        if (rawEntries == null) {
            return messages;
        }
        Set<String> seenMessageIds = new HashSet<>();
        for (String rawEntry : rawEntries) {
            toChatMessage(rawEntry).ifPresent(message -> {
                if (!isRecentDuplicate(seenMessageIds, message)) {
                    messages.add(message);
                }
            });
        }
        return messages;
    }

    private HistoryPage readProviderHistory(Conversation conversation, ConversationDetailQuery query) {
        persistence.requireInstagramSupport();
        int limit = query.limit() > 0 ? Math.min(query.limit(), MAX_HISTORY_LIMIT) : DEFAULT_HISTORY_LIMIT;
        long beforeId = ConversationCommands.parseCursor(query, Long.MAX_VALUE);
        List<ConversationMessage> rows = persistence.adapters().providerMessages.history(
                conversation.getSellerId(), conversation.getId(), beforeId, PageRequest.of(0, limit + 1));
        boolean hasMore = rows.size() > limit;
        List<ConversationMessage> page = rows.subList(0, Math.min(rows.size(), limit));
        String nextCursor = hasMore ? Long.toString(page.get(page.size() - 1).getId()) : null;
        var media = persistence.adapters().media;
        List<ConversationDTOs.ChatMessage> rawMessages = page.stream()
                .map(ConversationMessage::toChatMessage)
                .toList();
        List<ConversationDTOs.ChatMessage> messages = new ArrayList<>(
                media == null || rawMessages.isEmpty()
                        ? rawMessages
                        : media.enrichAll(conversation.getSellerId(), conversation.getId(), rawMessages));
        Collections.reverse(messages);
        return new HistoryPage(messages, nextCursor);
    }

    private Optional<ConversationDTOs.ChatMessage> toChatMessage(String rawEntry) {
        if (!StringUtils.hasText(rawEntry)) {
            return Optional.empty();
        }
        try {
            JsonNode node = objectMapper.readTree(rawEntry);
            String content = node.path("content").asText("");
            if (!StringUtils.hasText(content)) {
                return Optional.empty();
            }
            String id = ConversationCommands.firstMessageId(node);
            String effectiveId = StringUtils.hasText(id) ? id : UUID.randomUUID().toString();
            String role = ConversationCommands.normalizeRole(node.path("role").asText(""));
            Instant createdAt = ConversationCommands.parseCreatedAt(node);
            AiReplyMetadata metadata = AiReplyMetadata.from(
                    node.path("generationOutcome").asText(null), node.path("failureCategory").asText(null));
            return Optional.of(new ConversationDTOs.ChatMessage(
                    effectiveId, role, content, createdAt, null, null,
                    metadata.generationOutcome(), metadata.failureCategory(), null, null, null, null, null));
        } catch (Exception ignored) {
            return Optional.of(new ConversationDTOs.ChatMessage(
                    UUID.randomUUID().toString(), "AI", rawEntry, null, null,
                    null, null, null, null, null, null, null, null));
        }
    }

    private static boolean isRecentDuplicate(Set<String> seenMessageIds, ConversationDTOs.ChatMessage candidate) {
        String messageId = StringUtils.hasText(candidate.id()) ? candidate.id().trim() : null;
        if (!StringUtils.hasText(messageId)) {
            return false;
        }
        return !seenMessageIds.add(messageId);
    }

    Page<ConversationDTOs.ConversationSummary> listCustomers(CustomerPageQuery query) {
        PageRequest pageable = PageRequest.of(Math.max(query.page(), 0), Math.min(Math.max(query.size(), 1), 100));
        return persistence.conversations()
                .findBySellerIdOrderByLastActivityDesc(query.sellerId(), pageable)
                .map(c -> ConversationDTOs.ConversationSummary.fromEntity(c, 0));
    }

    ConversationDTOs.ConversationSummary getCustomer(CustomerLookupQuery query) {
        Conversation conversation = persistence.conversations().findBySellerIdAndId(query.sellerId(), query.customerId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Customer not found."));
        return ConversationDTOs.ConversationSummary.fromEntity(conversation, 0);
    }
}
