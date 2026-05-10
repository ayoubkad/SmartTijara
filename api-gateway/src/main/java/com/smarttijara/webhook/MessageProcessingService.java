package com.smarttijara.webhook;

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
    private final EvolutionApiService evolutionApiService;

    @Async
    public void processIncomingMessage(UUID sellerId, EvolutionWebhookPayload payload) {
        MDC.put("sellerId", sellerId.toString());
        try {
            if (payload == null) {
                log.warn("🔍 DEBUG WEBHOOK: Ignoring null payload for sellerId={}", sellerId);
                return;
            }

            // Tâche 2 : Filtrer les logs inutiles - ne logger succinctement que les événements non traités
            if (!"messages.upsert".equalsIgnoreCase(payload.event())) {
                log.info("🔍 DEBUG WEBHOOK: Received unhandled event sellerId={} event={}", sellerId, payload.event());
                return;
            }

            // Si c'est messages.upsert, on logge plus de détails mais sans l'apiKey (déjà géré par toString de payload)
            log.info("🔍 DEBUG WEBHOOK: Processing messages.upsert for sellerId={}", sellerId);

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
            } else {
                messages = List.of();
            }

            for (EvolutionWebhookPayload.WebhookMessage webhookMessage : messages) {
                if (webhookMessage == null || webhookMessage.key() == null) {
                    continue;
                }

                String messageId = webhookMessage.key().id();
                String remoteJid = webhookMessage.key().remoteJid();

                if (Boolean.TRUE.equals(webhookMessage.key().fromMe())) {
                    log.debug("🔍 DEBUG WEBHOOK: Skipping outgoing message messageId={}", messageId);
                    continue;
                }

                if (!StringUtils.hasText(remoteJid) || remoteJid.contains("@g.us")) {
                    log.debug("🔍 DEBUG WEBHOOK: Skipping invalid or group message remoteJid={} messageId={}", remoteJid, messageId);
                    continue;
                }

                String senderPhone = extractSenderPhone(remoteJid);
                String maskedPhone = maskPhone(senderPhone);

                // Tâche 3 : Masquage des données sensibles dans les logs
                log.info("🔍 DEBUG WEBHOOK: Processing messageId={} from={}", messageId, maskedPhone);

                if (!StringUtils.hasText(messageId)) {
                    log.warn("🔍 DEBUG WEBHOOK: Skipping message without id sellerId={}", sellerId);
                    continue;
                }

                String processedKey = "smarttijara:webhook:processed:" + messageId;
                if (Boolean.TRUE.equals(redisTemplate.hasKey(processedKey))) {
                    log.debug("🔍 DEBUG WEBHOOK: Message already processed messageId={}", messageId);
                    continue;
                }

                String processingKey = "smarttijara:webhook:processing:" + messageId;

                try {
                    Boolean acquiredProcessingLock = redisTemplate
                            .opsForValue()
                            .setIfAbsent(processingKey, "1", WEBHOOK_PROCESSING_TTL);

                    if (!Boolean.TRUE.equals(acquiredProcessingLock)) {
                        continue;
                    }

                    try {
                        String messageText = extractMessageText(webhookMessage.message());
                        if (!StringUtils.hasText(messageText)) {
                            log.debug("🔍 DEBUG WEBHOOK: Empty message text for messageId={}", messageId);
                            continue;
                        }

                        log.info("🔍 DEBUG WEBHOOK: Publishing message to chat:events for messageId={} (text length={})", 
                                messageId, messageText.length());
                        
                        java.util.Map<String, String> streamData = new java.util.HashMap<>();
                        streamData.put("messageId", messageId);
                        streamData.put("sellerId", sellerId.toString());
                        streamData.put("senderPhone", senderPhone);
                        streamData.put("messageText", messageText);
                        
                        redisTemplate.opsForStream().add("chat:events", streamData);

                        redisTemplate.opsForValue().set(processedKey, "1", WEBHOOK_IDEMPOTENCE_TTL);
                    } finally {
                        redisTemplate.delete(processingKey);
                    }
                } catch (Exception exception) {
                    log.error("🔍 DEBUG WEBHOOK: Exception during processing for messageId={} sellerId={} error={}",
                            messageId, sellerId, exception.getMessage());
                }
            }
        } finally {
            MDC.remove("sellerId");
        }
    }

    private static String maskPhone(String phone) {
        if (!StringUtils.hasText(phone) || phone.length() < 4) {
            return "****";
        }
        return "****" + phone.substring(phone.length() - 4);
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
