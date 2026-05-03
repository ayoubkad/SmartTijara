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
            if (payload == null || !"messages.upsert".equalsIgnoreCase(payload.event())) {
                String event = payload == null ? null : payload.event();
                log.debug("Ignoring unsupported webhook event sellerId={} event={}", sellerId, event);
                return;
            }

            List<EvolutionWebhookPayload.WebhookMessage> messages = payload.data() != null
                    && payload.data().messages() != null
                    ? payload.data().messages()
                    : List.of();

            for (EvolutionWebhookPayload.WebhookMessage webhookMessage : messages) {
                if (webhookMessage == null || webhookMessage.key() == null) {
                    continue;
                }

                if (StringUtils.hasText(webhookMessage.status())) {
                    log.debug("Ignoring webhook message with status sellerId={} status={}", sellerId, webhookMessage.status());
                    continue;
                }

                if (Boolean.TRUE.equals(webhookMessage.key().fromMe())) {
                    log.debug("Ignoring webhook message fromMe=true sellerId={}", sellerId);
                    continue;
                }

                String remoteJid = webhookMessage.key().remoteJid();
                if (!StringUtils.hasText(remoteJid) || remoteJid.contains("@g.us")) {
                    continue;
                }

                String senderPhone = extractSenderPhone(remoteJid);
                if (!StringUtils.hasText(senderPhone)) {
                    continue;
                }

                String messageId = webhookMessage.key().id();
                if (!StringUtils.hasText(messageId)) {
                    log.warn("Skipping whatsapp message without id sellerId={} senderPhone={}", sellerId, senderPhone);
                    continue;
                }

                String processedKey = "smarttijara:webhook:processed:" + messageId;
                if (Boolean.TRUE.equals(redisTemplate.hasKey(processedKey))) {
                    log.debug("Skipping already processed message sellerId={} messageId={}", sellerId, messageId);
                    continue;
                }

                String processingKey = "smarttijara:webhook:processing:" + messageId;

                try {
                    Boolean acquiredProcessingLock = redisTemplate
                            .opsForValue()
                            .setIfAbsent(processingKey, "1", WEBHOOK_PROCESSING_TTL);

                    if (!Boolean.TRUE.equals(acquiredProcessingLock)) {
                        log.warn(
                                "Ignoring duplicate/processing whatsapp message sellerId={} senderPhone={} messageId={}",
                                sellerId,
                                senderPhone,
                                messageId
                        );
                        continue;
                    }

                    try {
                        String messageText = extractMessageText(webhookMessage.message());
                        if (!StringUtils.hasText(messageText)) {
                            continue;
                        }

                        log.info(
                                "incoming_whatsapp_message sellerId={} senderPhone={} messageText={}",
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

                        log.info("Sending request to FastAPI (RAG Agent) sellerId={} senderPhone={}", sellerId, senderPhone);
                        AiModels.ChatResponse chatResponse = aiServiceClient.chat(chatRequest);

                        log.info(
                                "Received response from FastAPI (RAG Agent) sellerId={} senderPhone={} agentReply={}",
                                sellerId,
                                senderPhone,
                                chatResponse == null ? null : chatResponse.agentReply()
                        );

                        String agentReply = chatResponse == null ? null : chatResponse.agentReply();
                        if (!StringUtils.hasText(agentReply)) {
                            log.warn("Skipping outbound whatsapp reply with empty agent response sellerId={} senderPhone={}", sellerId, senderPhone);
                            continue;
                        }

                        try {
                            log.info("Sending reply to Evolution API sellerId={} remoteJid={}", sellerId, remoteJid);
                            evolutionApiService.sendTextMessage(sellerId, remoteJid, agentReply);
                            log.info("Successfully sent reply to Evolution API sellerId={} remoteJid={}", sellerId, remoteJid);
                        } catch (RuntimeException exception) {
                            log.error(
                                    "Failed sending whatsapp reply sellerId={} senderPhone={} remoteJid={}",
                                    sellerId,
                                    senderPhone,
                                    remoteJid,
                                    exception
                            );
                        }

                        redisTemplate.opsForValue().set(processedKey, "1", WEBHOOK_IDEMPOTENCE_TTL);
                    } finally {
                        redisTemplate.delete(processingKey);
                    }
                } catch (Exception exception) {
                    log.error(
                        "Failed processing whatsapp message sellerId={} senderPhone={} messageId={}",
                            sellerId,
                            senderPhone,
                            messageId,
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
        return atIndex > 0 ? remoteJid.substring(0, atIndex) : remoteJid;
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
