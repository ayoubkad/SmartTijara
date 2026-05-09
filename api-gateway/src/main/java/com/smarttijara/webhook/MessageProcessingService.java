package com.smarttijara.webhook;

import com.smarttijara.ai.AiModels;
import com.smarttijara.ai.AiServiceClient;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

@Slf4j
@Service
@RequiredArgsConstructor
public class MessageProcessingService {

    private static final Duration WEBHOOK_IDEMPOTENCE_TTL = Duration.ofHours(24);
    private static final Duration WEBHOOK_PROCESSING_TTL = Duration.ofMinutes(5);
    private static final String SELLER_NAME_KEY_PREFIX = "smarttijara:seller:name:";
    private static final String DEFAULT_STORE_NAME = "المتجر";

    private final StringRedisTemplate redisTemplate;
    private final AiServiceClient aiServiceClient;
    private final EvolutionApiService evolutionApiService;

    @Async
    public void processIncomingMessage(UUID sellerId, EvolutionWebhookPayload payload) {
        MDC.put("sellerId", sellerId.toString());
        try {
            log.info("🔍 DEBUG WEBHOOK: Full payload received for sellerId={}: {}", sellerId, payload);
            if (payload == null) {
                log.warn("🔍 DEBUG WEBHOOK: Ignoring null payload for sellerId={}", sellerId);
                return;
            }

            if (!"messages.upsert".equalsIgnoreCase(payload.event())) {
                log.warn("🔍 DEBUG WEBHOOK: Ignoring unsupported event type sellerId={} event={}", sellerId, payload.event());
                return;
            }

            List<EvolutionWebhookPayload.WebhookMessage> messages;
            if (payload.data() != null && payload.data().messages() != null) {
                messages = payload.data().messages();
            } else if (payload.data() != null && payload.data().key() != null) {
                // Fallback for versions where 'data' is the message itself
                messages = List.of(new EvolutionWebhookPayload.WebhookMessage(
                        payload.data().key(),
                        null,
                        payload.data().message(),
                        payload.data().status()
                ));
                log.info("🔍 DEBUG WEBHOOK: Using single message fallback from data object for sellerId={}", sellerId);
            } else {
                messages = List.of();
            }

            log.info("🔍 DEBUG WEBHOOK: Processing {} messages for sellerId={}", messages.size(), sellerId);

            for (EvolutionWebhookPayload.WebhookMessage webhookMessage : messages) {
                if (webhookMessage == null || webhookMessage.key() == null) {
                    log.warn("🔍 DEBUG WEBHOOK: Skipping null message or message without key for sellerId={}", sellerId);
                    continue;
                }

                String debugText = extractMessageText(webhookMessage.message());
                log.warn("🔍 DEBUG WEBHOOK: START messageId={}, event={}, status={}, fromMe={}, remoteJid={}, hasText={}, extractedText='{}'",
                        webhookMessage.key().id(),
                        payload.event(),
                        webhookMessage.status(),
                        webhookMessage.key().fromMe(),
                        webhookMessage.key().remoteJid(),
                        StringUtils.hasText(debugText),
                        debugText);

                if (StringUtils.hasText(webhookMessage.status())) {
                    log.info("🔍 DEBUG WEBHOOK: Skipping acknowledgment message status={} sellerId={} messageId={}", webhookMessage.status(), sellerId, webhookMessage.key().id());
                    continue;
                }

                if (Boolean.TRUE.equals(webhookMessage.key().fromMe())) {
                    log.warn("🔍 DEBUG WEBHOOK: Skipping message fromMe=true sellerId={} messageId={}", sellerId, webhookMessage.key().id());
                    continue;
                }

                String remoteJid = webhookMessage.key().remoteJid();
                if (!StringUtils.hasText(remoteJid)) {
                    log.warn("🔍 DEBUG WEBHOOK: Skipping message without remoteJid sellerId={} messageId={}", sellerId, webhookMessage.key().id());
                    continue;
                }

                if (remoteJid.contains("@g.us")) {
                    log.warn("🔍 DEBUG WEBHOOK: Skipping group message remoteJid={} sellerId={} messageId={}", remoteJid, sellerId, webhookMessage.key().id());
                    continue;
                }

                String senderPhone = extractSenderPhone(remoteJid);
                if (!StringUtils.hasText(senderPhone)) {
                    log.warn("🔍 DEBUG WEBHOOK: Could not extract sender phone from remoteJid={} sellerId={} messageId={}", remoteJid, sellerId, webhookMessage.key().id());
                    continue;
                }

                String messageId = webhookMessage.key().id();
                if (!StringUtils.hasText(messageId)) {
                    log.warn("🔍 DEBUG WEBHOOK: Skipping message without id sellerId={} senderPhone={}", sellerId, senderPhone);
                    continue;
                }

                String processedKey = "smarttijara:webhook:processed:" + messageId;
                if (Boolean.TRUE.equals(redisTemplate.hasKey(processedKey))) {
                    log.warn("🔍 DEBUG WEBHOOK: Message already processed sellerId={} messageId={}", sellerId, messageId);
                    continue;
                }

                String processingKey = "smarttijara:webhook:processing:" + messageId;

                try {
                    Boolean acquiredProcessingLock = redisTemplate
                            .opsForValue()
                            .setIfAbsent(processingKey, "1", WEBHOOK_PROCESSING_TTL);

                    if (!Boolean.TRUE.equals(acquiredProcessingLock)) {
                        log.warn(
                                "🔍 DEBUG WEBHOOK: Lock already acquired for messageId={} sellerId={}",
                                messageId,
                                sellerId
                        );
                        continue;
                    }

                    try {
                        String messageText = extractMessageText(webhookMessage.message());
                        if (!StringUtils.hasText(messageText)) {
                            log.warn("🔍 DEBUG WEBHOOK: Empty message text for messageId={} sellerId={}", messageId, sellerId);
                            continue;
                        }

                        log.info(
                                "🔍 DEBUG WEBHOOK: Forwarding to FastAPI sellerId={} senderPhone={} messageText={}",
                                sellerId,
                                senderPhone,
                                messageText
                        );

                        AiModels.ChatRequest chatRequest = new AiModels.ChatRequest(
                                sellerId,
                                senderPhone,
                                messageText,
                                resolveStoreName(sellerId)
                        );

                        log.info("🔍 DEBUG WEBHOOK: Calling aiServiceClient.chat for messageId={}", messageId);
                        AiModels.ChatResponse chatResponse = aiServiceClient.chat(chatRequest);

                        log.info(
                                "🔍 DEBUG WEBHOOK: Received response from FastAPI for messageId={} agentReply={}",
                                messageId,
                                chatResponse == null ? null : chatResponse.agentReply()
                        );

                        String agentReply = chatResponse == null ? null : chatResponse.agentReply();
                        if (!StringUtils.hasText(agentReply)) {
                            log.warn("🔍 DEBUG WEBHOOK: FastAPI returned empty reply for messageId={}", messageId);
                            continue;
                        }

                        try {
                            log.info("🔍 DEBUG WEBHOOK: Sending reply via evolutionApiService for messageId={}", messageId);
                            evolutionApiService.sendTextMessage(sellerId, senderPhone, agentReply);
                            log.info("🔍 DEBUG WEBHOOK: Successfully sent reply for messageId={}", messageId);
                        } catch (RuntimeException exception) {
                            log.error(
                                    "🔍 DEBUG WEBHOOK: Failed sending reply via Evolution API for messageId={} error={}",
                                    messageId,
                                    exception.getMessage()
                            );
                            throw exception;
                        }

                        redisTemplate.opsForValue().set(processedKey, "1", WEBHOOK_IDEMPOTENCE_TTL);
                    } finally {
                        redisTemplate.delete(processingKey);
                    }
                } catch (Exception exception) {
                    log.error(
                            "🔍 DEBUG WEBHOOK: Exception during processing for messageId={} sellerId={} error={}",
                            messageId,
                            sellerId,
                            exception.getMessage(),
                            exception
                    );
                }
            }
        } finally {
            MDC.remove("sellerId");
        }
    }

    private static String extractSenderPhone(String remoteJid) {
        int atIndex = remoteJid.indexOf('@');
        String phonePart = atIndex > 0 ? remoteJid.substring(0, atIndex) : remoteJid;
        return phonePart.replaceAll("\\D", "");
    }

    private static String extractMessageText(EvolutionWebhookPayload.MessageContent messageContent) {
        if (messageContent == null) {
            return null;
        }

        if (StringUtils.hasText(messageContent.conversation())) {
            return messageContent.conversation().trim();
        }

        if (messageContent.extendedTextMessage() instanceof EvolutionWebhookPayload.ExtendedTextMessage extendedTextMessage
                && StringUtils.hasText(extendedTextMessage.text())) {
            return extendedTextMessage.text().trim();
        }

        return null;
    }

    private String resolveStoreName(UUID sellerId) {
        String storeName = redisTemplate.opsForValue().get(SELLER_NAME_KEY_PREFIX + sellerId);
        return StringUtils.hasText(storeName) ? storeName.trim() : DEFAULT_STORE_NAME;
    }
}
