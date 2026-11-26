package com.smarttijara.conversation;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.common.PhoneNormalizer;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/** Transitions eligible customer conversations to ORDER_CONFIRMED and publishes the update after commit. */
@Slf4j
@Service
@RequiredArgsConstructor
public class ConversationOrderConfirmationService {

    private final ConversationRepository conversationRepository;
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    @Transactional
    public Optional<String> markOrderConfirmed(
            UUID sellerId, @Nullable UUID conversationId, @Nullable String customerPhone) {
        if (sellerId == null) {
            return Optional.empty();
        }
        Conversation conversation = resolveConversation(sellerId, conversationId, customerPhone);
        if (conversation == null) {
            return Optional.empty();
        }
        transitionIfEligible(conversation);
        return Optional.ofNullable(conversation.getChannel());
    }

    private Conversation resolveConversation(UUID sellerId, UUID conversationId, String customerPhone) {
        if (conversationId != null) {
            return conversationRepository.lockBySellerIdAndId(sellerId, conversationId)
                    .or(() -> conversationRepository.findBySellerIdAndId(sellerId, conversationId))
                    .orElse(null);
        }
        if (!StringUtils.hasText(customerPhone)) {
            return null;
        }
        String normalized = PhoneNormalizer.normalizeMoroccan(customerPhone);
        return conversationRepository.findBySellerIdAndCustomerPhone(sellerId, normalized).orElse(null);
    }

    private void transitionIfEligible(Conversation conversation) {
        String current = conversation.getStatus();
        if (MessageClassifier.HUMAN_TAKEN.equals(current)) {
            conversation.setPreviousStatus(MessageClassifier.ORDER_CONFIRMED);
            conversationRepository.save(conversation);
            return;
        }
        if (!MessageClassifier.canTransitionToOrderConfirmed(current)) {
            return;
        }
        conversation.setPreviousStatus(null);
        conversation.setStatus(MessageClassifier.ORDER_CONFIRMED);
        conversation.setPriorityScore(0);
        conversation.setLastActivity(Instant.now());
        Conversation saved = conversationRepository.save(conversation);
        ConversationStreamSupport.publishConversationAfterCommit(saved, redisTemplate, objectMapper);
        log.info("Transitioned conversationId={} sellerId={} from status={} to ORDER_CONFIRMED",
                saved.getId(), saved.getSellerId(), current);
    }
}
