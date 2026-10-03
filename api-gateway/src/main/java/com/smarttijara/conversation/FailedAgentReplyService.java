package com.smarttijara.conversation;

import com.smarttijara.webhook.EvolutionApiService;
import com.smarttijara.common.CustomerMessageSanitizer;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.retry.annotation.Backoff;
import org.springframework.retry.annotation.Retryable;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

@Slf4j
@Service
@RequiredArgsConstructor
public class FailedAgentReplyService {

    private static final String DLQ_LOCK_KEY = "smarttijara:locks:dlq:scheduler";
    private static final Duration DLQ_LOCK_TTL = Duration.ofSeconds(50);

    private final FailedAgentReplyRepository failedAgentReplyRepository;
    private final EvolutionApiService evolutionApiService;
    private final ConversationService conversationService;
    private final StringRedisTemplate redisTemplate;
    
    // Injecting a lazy proxy of itself to fix the Spring AOP self-invocation bypass
    private final ObjectProvider<FailedAgentReplyService> selfProvider;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void saveFailedReply(UUID sellerId, String phone, String agentReply, String errorReason) {
        try {
            FailedAgentReply failedReply = new FailedAgentReply();
            failedReply.setSellerId(sellerId);
            failedReply.setPhone(phone);
            failedReply.setAgentReply(agentReply);
            failedReply.setErrorReason(errorReason);
            failedReply.setResolved(false);
            failedAgentReplyRepository.save(failedReply);
            log.info("Saved failed agent reply to dead-letter queue for sellerId={}, phone={}", sellerId, phone);
        } catch (Exception e) {
            log.error("CRITICAL: Could not persist failed agent reply to dead-letter queue for sellerId={}, phone={}, error={}", sellerId, phone, e.getMessage(), e);
        }
    }

    /**
     * Housekeeping task to retry sending failed AI replies.
     * Uses a distributed lock to prevent multi-instance collisions.
     */
    @Scheduled(fixedDelay = 60000, initialDelay = 60000)
    public void retryFailedReplies() {
        Boolean acquired = redisTemplate.opsForValue().setIfAbsent(DLQ_LOCK_KEY, "1", DLQ_LOCK_TTL);
        if (!Boolean.TRUE.equals(acquired)) {
            log.debug("DLQ Housekeeping: Lock already held by another gateway instance. Skipping execution.");
            return;
        }

        try {
            List<FailedAgentReply> failedReplies = failedAgentReplyRepository.findByResolvedFalseOrderByCreatedAtAsc(PageRequest.of(0, 50));
            if (failedReplies.isEmpty()) {
                return;
            }

            log.info("DLQ Housekeeping: Distributed lock acquired. Processing {} failed agent replies.", failedReplies.size());

            for (FailedAgentReply reply : failedReplies) {
                processSingleRetry(reply);
            }
        } finally {
            redisTemplate.delete(DLQ_LOCK_KEY);
        }
    }

    private void processSingleRetry(FailedAgentReply reply) {
        try {
            selfProvider.getObject().tryDeliverReply(reply);
        } catch (Exception e) {
            log.warn("DLQ Recovery Failed: Still cannot send reply for id={}, phone={}. Error: {}", reply.getId(), reply.getPhone(), e.getMessage());
        }
    }

    @Retryable(
            value = {Exception.class},
            backoff = @Backoff(delay = 5000, maxDelay = 300000, multiplier = 3.0)
    )
    public void tryDeliverReply(FailedAgentReply reply) {
        // Keep pending replies for a later connected retry; logout must pause automation too.
        try {
            conversationService.requireWhatsAppAvailable(reply.getSellerId());
        } catch (ResponseStatusException exception) {
            if (exception.getStatusCode() != HttpStatus.CONFLICT) {
                throw exception;
            }
            log.debug("DLQ retry paused while WhatsApp is unavailable for reply id={}", reply.getId());
            return;
        }
        String mockEnv = System.getenv("MOCK_DELIVERY_MODE");
        if ("true".equalsIgnoreCase(mockEnv) || "active".equalsIgnoreCase(mockEnv)) {
            log.info("MOCK_DELIVERY_MODE is active/true. Skipping network dispatch for reply id={}", reply.getId());
            selfProvider.getObject().deleteReplyAtomically(reply.getId());
            return;
        }

        String remoteJid = reply.getPhone().contains("@") ? reply.getPhone() : reply.getPhone() + "@s.whatsapp.net";
        evolutionApiService.sendTextMessage(reply.getSellerId(), remoteJid,
                CustomerMessageSanitizer.forCustomer(reply.getAgentReply()));
        
        // Using the proxy reference to ensure the @Transactional advice is applied
        selfProvider.getObject().deleteReplyAtomically(reply.getId());
        log.info("DLQ Recovery Success: Retried and purged failed reply id={} for phone={}", reply.getId(), reply.getPhone());
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void deleteReplyAtomically(Long id) {
        failedAgentReplyRepository.deleteById(id);
    }
}
