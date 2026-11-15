package com.smarttijara.conversation;

import com.smarttijara.auth.Seller;
import com.smarttijara.common.LogSanitizer;
import com.smarttijara.conversation.ConversationCommands.ConversationReopenCommand;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

/** Manages conversation status transitions, escalations, customer CRUD, deletion, and stuck-AI auto-release. */
@RequiredArgsConstructor
@Slf4j
class ConversationLifecycleService {
    private static final String TERMINAL_FAILURE_LAST_MESSAGE = "⚠️ فشل الرد الآلي - يتطلب تدخل بشري";

    private final ConversationPersistenceGateway persistence;
    private final ConversationMessagePublisher publisher;

    ConversationDTOs.ConversationSummary takeover(UUID sellerId, UUID conversationId) {
        return transitionAndCancelAi(sellerId, conversationId, conversation -> {
            if (!MessageClassifier.HUMAN_TAKEN.equals(conversation.getStatus())) {
                conversation.setPreviousStatus(conversation.getStatus());
                conversation.setStatus(MessageClassifier.HUMAN_TAKEN);
            }
            conversation.setLastActivity(Instant.now());
        });
    }

    ConversationDTOs.ConversationSummary resolve(UUID sellerId, UUID conversationId) {
        return transitionAndCancelAi(sellerId, conversationId, conversation -> {
            if (!MessageClassifier.RESOLVED.equals(conversation.getStatus())) {
                conversation.setPreviousStatus(null);
                conversation.setStatus(MessageClassifier.RESOLVED);
                conversation.setPriorityScore(0);
                conversation.setLastActivity(Instant.now());
            }
        });
    }

    private ConversationDTOs.ConversationSummary transitionAndCancelAi(
            UUID sellerId, UUID conversationId, Consumer<Conversation> mutator) {
        Conversation conversation = persistence.findOwnedConversationForMutation(sellerId, conversationId);
        mutator.accept(conversation);
        persistence.cancelPendingAi(conversation);
        Conversation saved = persistence.conversations().save(conversation);
        publisher.publish(saved);
        return ConversationDTOs.ConversationSummary.fromEntity(saved, 0);
    }

    ConversationDTOs.ConversationSummary release(UUID sellerId, UUID conversationId) {
        Conversation conversation = persistence.findOwnedConversationForMutation(sellerId, conversationId);
        if (MessageClassifier.HUMAN_TAKEN.equals(conversation.getStatus())) {
            restoreReleasedStatus(conversation, conversationId);
        }
        Conversation saved = persistence.conversations().save(conversation);
        publisher.publish(saved);
        return ConversationDTOs.ConversationSummary.fromEntity(saved, 0);
    }

    private void restoreReleasedStatus(Conversation conversation, UUID conversationId) {
        if (conversation.isInstagram()) {
            conversation.setStatus(MessageClassifier.HOT_LEAD.equals(conversation.getPreviousStatus())
                    ? MessageClassifier.HOT_LEAD
                    : MessageClassifier.AI_HANDLING);
            conversation.setPreviousStatus(null);
            conversation.setLastActivity(Instant.now());
            return;
        }
        String previousStatus = conversation.getPreviousStatus();
        if (previousStatus == null) {
            previousStatus = persistence.redis().opsForValue().get(ConversationCommands.previousStatusKey(conversationId));
        }
        conversation.setStatus(ConversationCommands.resolveReleaseStatus(new ConversationCommands.ReleaseStatusSpec(
                previousStatus, conversation.getLastMessageRole(), conversation.getLastMessage())));
        conversation.setPreviousStatus(null);
        conversation.setLastActivity(Instant.now());
        persistence.redis().delete(ConversationCommands.previousStatusKey(conversationId));
    }

    void reopenIfResolved(ConversationReopenCommand cmd) {
        String phone = ConversationCommands.normalizePhone(cmd.customerPhone());
        persistence.conversations().findBySellerIdAndCustomerPhone(cmd.sellerId(), phone)
                .ifPresent(conversation -> {
                    if (MessageClassifier.RESOLVED.equals(conversation.getStatus())) {
                        applyResolvedReopen(conversation, cmd, phone);
                    }
                });
    }

    private void applyResolvedReopen(Conversation conversation, ConversationReopenCommand cmd, String phone) {
        String targetStatus = resolveReopenTargetStatus(cmd.newStatus());
        conversation.setPreviousStatus(null);
        conversation.setStatus(targetStatus);
        conversation.setPriorityScore(MessageClassifier.priorityDelta(targetStatus));
        if (StringUtils.hasText(cmd.lastMessage())) {
            conversation.setLastMessage(cmd.lastMessage().trim());
        }
        conversation.setLastMessageRole("CUSTOMER");
        if (StringUtils.hasText(cmd.messageId())) {
            conversation.setLastMessageId(cmd.messageId());
        }
        conversation.setLastActivity(Instant.now());
        Conversation saved = persistence.conversations().save(conversation);
        publisher.publish(saved);
        log.info("Reopened resolved conversation id={} sellerId={} phone={} status={}",
                saved.getId(), cmd.sellerId(), phone, saved.getStatus());
    }

    private static String resolveReopenTargetStatus(String newStatus) {
        String targetStatus = MessageClassifier.normalizeStatus(newStatus);
        if (MessageClassifier.RESOLVED.equals(targetStatus) || MessageClassifier.HUMAN_TAKEN.equals(targetStatus)) {
            return MessageClassifier.AI_HANDLING;
        }
        return targetStatus;
    }

    ConversationDTOs.ConversationSummary escalateToRequiresAttention(UUID sellerId, String customerPhone, String reason) {
        if (!StringUtils.hasText(customerPhone)) {
            throw new IllegalArgumentException("Customer phone is required.");
        }
        String phone = ConversationCommands.normalizePhone(customerPhone);
        Conversation conversation = persistence.findOwnedWhatsAppConversationForMutation(sellerId, phone)
                .orElseGet(() -> newEscalatedConversation(sellerId, phone));
        if (isTerminalManualOrResolvedStatus(conversation.getStatus())) {
            return ConversationDTOs.ConversationSummary.fromEntity(conversation, 0);
        }
        applyEscalationFields(conversation);
        Conversation saved = persistence.persistConversation(conversation);
        publisher.publish(saved);
        log.warn("Conversation escalated to REQUIRES_ATTENTION sellerId={} phone={} reason={}",
                sellerId, phone, LogSanitizer.sanitize(reason));
        return ConversationDTOs.ConversationSummary.fromEntity(saved, 0);
    }

    private Conversation newEscalatedConversation(UUID sellerId, String phone) {
        persistence.ensureSellerExists(sellerId);
        Conversation created = new Conversation();
        created.setSellerId(sellerId);
        created.setCustomerPhone(phone);
        created.setPriorityScore(0);
        return created;
    }

    private static boolean isTerminalManualOrResolvedStatus(String status) {
        return MessageClassifier.HUMAN_TAKEN.equals(status) || MessageClassifier.RESOLVED.equals(status);
    }

    private static void applyEscalationFields(Conversation conversation) {
        if (!MessageClassifier.REQUIRES_ATTENTION.equals(conversation.getStatus())) {
            conversation.setPreviousStatus(conversation.getStatus());
        }
        conversation.setStatus(MessageClassifier.REQUIRES_ATTENTION);
        conversation.setPriorityScore(Math.max(
                ConversationCommands.safePriority(conversation),
                MessageClassifier.priorityDelta(MessageClassifier.REQUIRES_ATTENTION)));
        conversation.setLastMessage(TERMINAL_FAILURE_LAST_MESSAGE);
        conversation.setLastMessageRole("AI");
        conversation.setLastActivity(Instant.now());
    }

    ConversationDTOs.ConversationSummary createCustomer(UUID sellerId, String name, String rawPhone) {
        String phone = validateNormalizedCustomerPhone(rawPhone);
        Conversation conversation = persistence.conversations()
                .findBySellerIdAndCustomerPhone(sellerId, phone)
                .orElseGet(() -> newCustomerConversation(sellerId, phone));
        if (StringUtils.hasText(name)) {
            conversation.setCustomerName(ConversationCommands.truncateCustomerName(name));
        }
        Conversation saved = persistence.persistConversation(conversation);
        publisher.publish(saved);
        return ConversationDTOs.ConversationSummary.fromEntity(saved, 0);
    }

    private Conversation newCustomerConversation(UUID sellerId, String phone) {
        persistence.ensureSellerExists(sellerId);
        Conversation created = new Conversation();
        created.setSellerId(sellerId);
        created.setCustomerPhone(phone);
        created.setPriorityScore(0);
        created.setStatus(MessageClassifier.AI_HANDLING);
        created.setLastActivity(Instant.now());
        return created;
    }

    ConversationDTOs.ConversationSummary updateCustomer(UUID sellerId, UUID id, String name, String rawPhone) {
        Conversation conversation = persistence.conversations().findBySellerIdAndId(sellerId, id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Customer not found."));
        if (conversation.isInstagram() && rawPhone != null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "INSTAGRAM_PHONE_EDIT_UNSUPPORTED");
        }
        if (name != null) {
            conversation.setCustomerName(StringUtils.hasText(name) ? ConversationCommands.truncateCustomerName(name) : null);
        }
        if (rawPhone != null) {
            conversation.setCustomerPhone(validateAndCheckUniqueCustomerPhone(sellerId, id, rawPhone));
        }
        conversation.setLastActivity(Instant.now());
        Conversation saved = persistence.conversations().save(conversation);
        publisher.publish(saved);
        return ConversationDTOs.ConversationSummary.fromEntity(saved, 0);
    }

    private static String validateNormalizedCustomerPhone(String rawPhone) {
        if (!StringUtils.hasText(rawPhone)) {
            throw new IllegalArgumentException("Phone is required.");
        }
        String phone = ConversationCommands.normalizePhone(rawPhone.trim());
        if (phone.length() < 8 || phone.length() > 15) {
            throw new IllegalArgumentException("Phone must be 8-15 digits after normalization.");
        }
        return phone;
    }

    private String validateAndCheckUniqueCustomerPhone(UUID sellerId, UUID id, String rawPhone) {
        if (!StringUtils.hasText(rawPhone)) {
            throw new IllegalArgumentException("Phone must not be empty.");
        }
        String phone = ConversationCommands.normalizePhone(rawPhone.trim());
        if (phone.length() < 8 || phone.length() > 15) {
            throw new IllegalArgumentException("Phone must be 8-15 digits after normalization.");
        }
        persistence.conversations().findBySellerIdAndCustomerPhone(sellerId, phone)
                .filter(existing -> !existing.getId().equals(id))
                .ifPresent(ignored -> {
                    throw new IllegalArgumentException("Phone number already in use by another customer.");
                });
        return phone;
    }

    void deleteConversation(UUID sellerId, UUID conversationId) {
        Conversation conversation = persistence.conversations().findBySellerIdAndId(sellerId, conversationId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Conversation not found."));
        String avatarPublicId = conversation.getCustomerAvatarPublicId();
        persistence.conversations().detachOrdersFromConversation(conversationId);
        persistence.conversations().delete(conversation);
        clearDeletedConversationRedisState(sellerId, conversationId, conversation);
        publisher.publishAfterCommit(() -> persistence.invalidateDashboardOverviewCache(sellerId));
        var profileService = persistence.adapters().instagramCustomerProfileService;
        if (StringUtils.hasText(avatarPublicId) && profileService != null) {
            profileService.deleteAvatarAsync(avatarPublicId);
        }
    }

    private void clearDeletedConversationRedisState(UUID sellerId, UUID conversationId, Conversation conversation) {
        if (!conversation.isInstagram()) {
            String phone = ConversationCommands.normalizePhone(conversation.getCustomerPhone());
            persistence.redis().delete(ConversationCommands.historyKey(new ConversationCommands.SessionScope(sellerId, phone)));
            persistence.redis().delete("livechat:buffer:" + sellerId + ":" + phone);
            persistence.redis().delete("livechat:timer:" + sellerId + ":" + phone);
            persistence.redis().delete("livechat:lock:" + sellerId + ":" + phone);
        }
        persistence.redis().delete(ConversationCommands.previousStatusKey(conversationId));
    }

    void autoReleaseStuckConversations() {
        Instant cutoff = Instant.now().minus(persistence.adapters().autoReleaseMinutes, ChronoUnit.MINUTES);
        List<Conversation> stuck = persistence.conversations().findStuckHumanTakenConversations(cutoff);
        if (stuck.isEmpty()) {
            return;
        }
        log.info("Auto-releasing {} stuck HUMAN_TAKEN conversations (cutoff={})", stuck.size(), cutoff);
        Map<UUID, Seller> sellersById = loadSellersById(stuck);
        for (Conversation conversation : stuck) {
            tryAutoReleaseConversation(conversation, sellersById);
        }
    }

    private Map<UUID, Seller> loadSellersById(List<Conversation> stuck) {
        Set<UUID> sellerIds = new HashSet<>();
        for (Conversation conversation : stuck) {
            if (conversation.getSellerId() != null) {
                sellerIds.add(conversation.getSellerId());
            }
        }
        Map<UUID, Seller> sellersById = new HashMap<>();
        if (sellerIds.isEmpty() || persistence.sellers() == null) {
            return sellersById;
        }
        for (Seller seller : persistence.sellers().findAllById(sellerIds)) {
            sellersById.put(seller.getId(), seller);
        }
        return sellersById;
    }

    private void tryAutoReleaseConversation(Conversation conversation, Map<UUID, Seller> sellersById) {
        try {
            if (!isChannelAiEnabledForConversation(conversation, sellersById)) {
                return;
            }
            conversation.setStatus(resolveAutoReleaseTargetStatus(conversation));
            conversation.setPreviousStatus(null);
            conversation.setLastActivity(Instant.now());
            persistence.conversations().save(conversation);
            publisher.publish(conversation);
            logAutoReleasedConversation(conversation);
        } catch (Exception exception) {
            log.warn("Failed to auto-release conversation id={} error={}", conversation.getId(), exception.getMessage());
        }
    }

    private static boolean isChannelAiEnabledForConversation(Conversation conversation, Map<UUID, Seller> sellersById) {
        if (conversation.getSellerId() == null) {
            return true;
        }
        Seller seller = sellersById.get(conversation.getSellerId());
        if (seller == null) {
            return true;
        }
        return conversation.isInstagram() ? seller.isInstagramAiEnabled() : seller.isWhatsappAiEnabled();
    }

    private static String resolveAutoReleaseTargetStatus(Conversation conversation) {
        String previousStatus = conversation.getPreviousStatus();
        if (conversation.isInstagram()) {
            return MessageClassifier.HOT_LEAD.equals(previousStatus)
                    ? MessageClassifier.HOT_LEAD
                    : MessageClassifier.AI_HANDLING;
        }
        return previousStatus != null ? previousStatus : MessageClassifier.AI_HANDLING;
    }

    private static void logAutoReleasedConversation(Conversation conversation) {
        if (conversation.isInstagram()) {
            log.info("event=CONVERSATION_AI_AUTO_RESUMED channel=INSTAGRAM conversation_id={} seller_id={} reason=TAKEOVER_TIMEOUT_EXPIRED",
                    conversation.getId(), conversation.getSellerId());
        }
        log.info("Auto-released conversation id={} sellerId={} restoredStatus={}",
                conversation.getId(), conversation.getSellerId(), conversation.getStatus());
    }
}
