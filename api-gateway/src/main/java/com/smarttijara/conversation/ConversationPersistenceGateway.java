package com.smarttijara.conversation;

import com.smarttijara.auth.AuthDTOs;
import com.smarttijara.auth.Seller;
import com.smarttijara.auth.SellerRepository;
import com.smarttijara.conversation.ConversationCommands.RuntimeAdapters;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Shared JPA locking, seller guard checks, Redis AI epoch management, and runtime adapter access. */
@RequiredArgsConstructor
@Slf4j
class ConversationPersistenceGateway {
    private static final RedisScript<Long> CANCEL_WHATSAPP_BATCH_SCRIPT = new DefaultRedisScript<>(
            """
            local epoch = redis.call('INCR', KEYS[1])
            redis.call('DEL', KEYS[2], KEYS[3])
            redis.call('SREM', KEYS[4], KEYS[2])
            return epoch
            """,
            Long.class);

    private final ConversationRepository conversationRepository;
    private final SellerRepository sellerRepository;
    private final StringRedisTemplate redisTemplate;
    private final RuntimeAdapters adapters;

    ConversationRepository conversations() {
        return conversationRepository;
    }

    SellerRepository sellers() {
        return sellerRepository;
    }

    StringRedisTemplate redis() {
        return redisTemplate;
    }

    RuntimeAdapters adapters() {
        return adapters;
    }

    Conversation findOwnedConversation(UUID sellerId, UUID conversationId) {
        return conversationRepository.findBySellerIdAndId(sellerId, conversationId)
                .orElseThrow(() -> new IllegalArgumentException("Conversation not found."));
    }

    Conversation findOwnedConversationForMutation(UUID sellerId, UUID conversationId) {
        return conversationRepository.lockBySellerIdAndId(sellerId, conversationId)
                .orElseThrow(() -> new IllegalArgumentException("Conversation not found."));
    }

    Optional<Conversation> findOwnedWhatsAppConversationForMutation(UUID sellerId, String phone) {
        return conversationRepository.findOwnedWhatsAppIdByPhone(sellerId, phone)
                .flatMap(id -> conversationRepository.lockBySellerIdAndId(sellerId, id));
    }

    void requireInstagramSupport() {
        if (adapters.providerMessages == null || adapters.instagramMessagingGateway == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "INSTAGRAM_UNAVAILABLE");
        }
    }

    void requireWhatsAppAvailable(UUID sellerId) {
        boolean ready = sellerRepository.findById(sellerId)
                .map(seller -> seller.getWhatsAppStatus() == AuthDTOs.WhatsAppProvisioningStatus.READY)
                .orElse(false);
        if (!ready) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "WHATSAPP_UNAVAILABLE");
        }
    }

    boolean isInstagramAiEnabled(UUID sellerId) {
        if (sellerId == null) {
            return false;
        }
        try {
            return sellerRepository.findById(sellerId)
                    .map(Seller::isInstagramAiEnabled)
                    .orElse(true);
        } catch (Exception ignored) {
            return true;
        }
    }

    long whatsAppAiEpoch(UUID sellerId, UUID conversationId) {
        String value = redisTemplate.opsForValue().get(ConversationService.whatsAppAiEpochKey(sellerId, conversationId));
        if (value == null) {
            return 0;
        }
        try {
            long epoch = Long.parseLong(value);
            if (epoch >= 0) {
                return epoch;
            }
        } catch (NumberFormatException ignored) {
        }
        throw new IllegalStateException("WhatsApp AI epoch unavailable.");
    }

    void cancelPendingAi(Conversation conversation) {
        if (conversation.isInstagram()) {
            if (adapters.aiTurns != null) {
                adapters.aiTurns.cancelPending(conversation.getSellerId(), conversation.getId());
            }
            return;
        }
        String lane = conversation.getSellerId() + ":WHATSAPP:" + conversation.getId();
        Long epoch = redisTemplate.execute(CANCEL_WHATSAPP_BATCH_SCRIPT, List.of(
                ConversationService.whatsAppAiEpochKey(conversation.getSellerId(), conversation.getId()),
                "buffer:" + lane, "timer:" + lane, "smarttijara:active_buffers"));
        if (epoch == null) {
            throw new IllegalStateException("WhatsApp AI cancellation unavailable.");
        }
    }

    /** Persists a conversation, merging concurrent same-tenant phone inserts onto the existing row. */
    Conversation persistConversation(Conversation conversation) {
        if (conversation.getId() == null) {
            ensureSellerExists(conversation.getSellerId());
        }
        try {
            return conversationRepository.save(conversation);
        } catch (DataIntegrityViolationException exception) {
            if (!ConversationCommands.isSellerCustomerPhoneConflict(exception)) {
                throw exception;
            }
            return mergeConflictingInsert(conversation, exception);
        }
    }

    private Conversation mergeConflictingInsert(Conversation conversation, DataIntegrityViolationException exception) {
        log.warn("Concurrent insert for sellerId={} phone={}, merging into existing conversation",
                conversation.getSellerId(), conversation.getCustomerPhone());
        return conversationRepository
                .findBySellerIdAndCustomerPhone(conversation.getSellerId(), conversation.getCustomerPhone())
                .map(existing -> {
                    ConversationCommands.copyConversationState(conversation, existing);
                    return conversationRepository.save(existing);
                })
                .orElseThrow(() -> exception);
    }

    void ensureSellerExists(UUID sellerId) {
        if (!sellerRepository.existsById(sellerId)) {
            log.warn("Cannot create conversation: seller was deleted (likely by abandoned account cleanup) sellerId={}", sellerId);
            throw new SellerDeletedException(sellerId);
        }
    }

    void invalidateDashboardOverviewCache(UUID sellerId) {
        try {
            redisTemplate.delete(ConversationCommands.DASHBOARD_OVERVIEW_CACHE_KEY_PREFIX + sellerId);
        } catch (Exception exception) {
            log.warn("Could not invalidate dashboard overview cache sellerId={} error={}",
                    sellerId, exception.getMessage());
        }
    }
}
