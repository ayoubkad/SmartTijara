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
            // A degraded reply gets one transport attempt; its failed record must never become an automatic resend.
            failedReply.setResolved(metadata.degraded());
            failedReply.setEscalationNotice(escalationNotice);
            failedReply.setAiConversationId(aiConversationId);
            failedReply.setAiEpoch(aiEpoch);
            failedReply.setGenerationOutcome(metadata.generationOutcome());
            failedReply.setFailureCategory(metadata.failureCategory());
            failedAgentReplyRepository.save(failedReply);
            log.info("WHATSAPP_AI_REPLY_{} sellerId={} reason=DELIVERY_FAILED", metadata.degraded() ? "TERMINAL" : "QUEUED", sellerId);
        } catch (Exception e) {
            log.error("WHATSAPP_AI_REPLY_DLQ_FAILED sellerId={} reason={}", sellerId, e.getClass().getSimpleName());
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
            log.warn("WHATSAPP_AI_REPLY_RETRY_FAILED replyId={} reason={}", reply.getId(), e.getClass().getSimpleName());
        }
    }

    @Retryable(
            value = {Exception.class},
            backoff = @Backoff(delay = 5000, maxDelay = 300000, multiplier = 3.0)
    )
    public void tryDeliverReply(FailedAgentReply reply) {
        boolean accepted;
        AiReplyMetadata metadata = AiReplyMetadata.from(reply.getGenerationOutcome(), reply.getFailureCategory());
        if (metadata.degraded()) {
            selfProvider.getObject().deleteReplyAtomically(reply.getId());
            log.info("WHATSAPP_AI_REPLY_RETRY_SKIPPED replyId={} reason=DEGRADED_DELIVERY_NOT_REPLAYABLE", reply.getId());
            return;
        }
        try {
            accepted = !metadata.legacy()
                    ? conversationService.dispatchWhatsAppAiReply(reply.getSellerId(), reply.getPhone(),
                            CustomerMessageSanitizer.forCustomer(reply.getAgentReply()), null, null, reply.isEscalationNotice(),
                            reply.getAiConversationId(), reply.getAiEpoch(), metadata)
                    : reply.getAiEpoch() == null
                    ? conversationService.dispatchWhatsAppAiReply(reply.getSellerId(), reply.getPhone(),
                            CustomerMessageSanitizer.forCustomer(reply.getAgentReply()), null, null, reply.isEscalationNotice())
                    : conversationService.dispatchWhatsAppAiReply(reply.getSellerId(), reply.getPhone(),
                            CustomerMessageSanitizer.forCustomer(reply.getAgentReply()), null, null, reply.isEscalationNotice(),
                            reply.getAiConversationId(), reply.getAiEpoch());
        } catch (ResponseStatusException exception) {
            if (exception.getStatusCode() == HttpStatus.CONFLICT
                    && "WHATSAPP_UNAVAILABLE".equals(exception.getReason())) {
                log.debug("DLQ retry paused while WhatsApp is unavailable for reply id={}", reply.getId());
                return;
            }
            if (!"WHATSAPP_REPLY_ACCEPTED_HISTORY_FAILED".equals(exception.getReason())) throw exception;
            // The provider already accepted: retrying would risk a duplicate.
            accepted = true;
            log.error("WHATSAPP_AI_REPLY_HISTORY_FAILED replyId={} reason=PROVIDER_ALREADY_ACCEPTED", reply.getId());
        }
        // Using the proxy reference to ensure the @Transactional advice is applied
        selfProvider.getObject().deleteReplyAtomically(reply.getId());
        log.info("WHATSAPP_AI_REPLY_RETRY_COMPLETED replyId={} result={}", reply.getId(), accepted ? "ACCEPTED" : "INELIGIBLE_OR_MOCK");
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void deleteReplyAtomically(Long id) {
        failedAgentReplyRepository.deleteById(id);
    }
}
