package com.smarttijara.conversation;

import com.smarttijara.webhook.EvolutionApiService;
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
        saveFailedReply(sellerId, phone, agentReply, errorReason, false);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void saveFailedReply(UUID sellerId, String phone, String agentReply, String errorReason,
            boolean escalationNotice) {
        saveFailedReply(sellerId, phone, agentReply, errorReason, escalationNotice, null, null);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void saveFailedReply(UUID sellerId, String phone, String agentReply, String errorReason,
            boolean escalationNotice, UUID aiConversationId, Long aiEpoch) {
        saveFailedReply(sellerId, phone, agentReply, errorReason, escalationNotice, aiConversationId, aiEpoch,
                AiReplyMetadata.LEGACY);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void saveFailedReply(UUID sellerId, String phone, String agentReply, String errorReason,
            boolean escalationNotice, UUID aiConversationId, Long aiEpoch, AiReplyMetadata metadata) {
        metadata = AiReplyMetadata.from(metadata.generationOutcome(), metadata.failureCategory());
        if ((aiConversationId == null) != (aiEpoch == null) || (aiEpoch != null && aiEpoch < 0))
            throw new IllegalArgumentException("Invalid AI epoch binding.");
        try {
            FailedAgentReply failedReply = new FailedAgentReply();
            failedReply.setSellerId(sellerId);
            failedReply.setPhone(phone);
            failedReply.setAgentReply(agentReply);
            failedReply.setErrorReason(errorReason);
            // Evolution failures do not reliably distinguish refusal from an accepted request whose acknowledgment was lost.
            // This record has no durable source identity and must never become an automatic resend.
            failedReply.setResolved(true);
            failedReply.setEscalationNotice(escalationNotice);
            failedReply.setAiConversationId(aiConversationId);
            failedReply.setAiEpoch(aiEpoch);
            failedReply.setGenerationOutcome(metadata.generationOutcome());
            failedReply.setFailureCategory(metadata.failureCategory());
            failedAgentReplyRepository.save(failedReply);
            log.info("WHATSAPP_AI_REPLY_TERMINAL sellerId={} reason=DELIVERY_FAILED", sellerId);
        } catch (Exception e) {
            log.error("WHATSAPP_AI_REPLY_DLQ_FAILED sellerId={} reason={}", sellerId, e.getClass().getSimpleName());
        }
    }

    /**
     * Housekeeping retires historical source-less failures while preserving their evidence.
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
            log.warn("WHATSAPP_AI_REPLY_RETIREMENT_FAILED replyId={} reason={}", reply.getId(), e.getClass().getSimpleName());
        }
    }

    /** Legacy method name retained for callers; an ambiguous reply is never replayed. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void tryDeliverReply(FailedAgentReply reply) {
        reply.setResolved(true);
        failedAgentReplyRepository.save(reply);
        log.info("WHATSAPP_AI_REPLY_RETRY_SKIPPED replyId={} reason=DELIVERY_NOT_REPLAYABLE", reply.getId());
    }
}
