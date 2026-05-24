package com.smarttijara.webhook;

import com.fasterxml.jackson.databind.JsonNode;
import com.smarttijara.common.LogSanitizer;
import com.smarttijara.common.PhoneNormalizer;
import com.smarttijara.conversation.ConversationService;
import com.smarttijara.conversation.MessageClassifier;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
    private final ConversationService conversationService;

    @Async
    public void processIncomingMessage(UUID sellerId, EvolutionWebhookPayload payload) {
        processIncomingMessage(sellerId, payload, null);
    }

    @Async
    public void processIncomingMessage(UUID sellerId, EvolutionWebhookPayload payload, JsonNode rawWebhookNode) {
        MDC.put("sellerId", sellerId.toString());
        try {
            if (payload == null) {
                log.warn("🔍 DEBUG WEBHOOK: Ignoring null payload for sellerId={}", sellerId);
                return;
            }

            // Tâche 2 : Filtrer les logs inutiles - ne logger succinctement que les événements non traités
            if (!"messages.upsert".equalsIgnoreCase(payload.event())) {
                log.info("🔍 DEBUG WEBHOOK: Received unhandled event sellerId={} event={}",
                        sellerId, logSafe(payload.event()));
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

            Map<String, JsonNode> rawWebhookMessagesById = buildRawWebhookMessagesById(rawWebhookNode);

            for (EvolutionWebhookPayload.WebhookMessage webhookMessage : messages) {
                if (webhookMessage == null || webhookMessage.key() == null) {
                    continue;
                }

                String messageId = webhookMessage.key().id();
                String remoteJid = webhookMessage.key().remoteJid();
                boolean fromMe = Boolean.TRUE.equals(webhookMessage.key().fromMe());

                if (!StringUtils.hasText(remoteJid) || remoteJid.contains("@g.us")) {
                    log.debug("🔍 DEBUG WEBHOOK: Skipping invalid or group message remoteJid={} messageId={}",
                            logSafe(remoteJid), logSafe(messageId));
                    continue;
                }

                String senderPhone = extractSenderPhone(remoteJid);
                String maskedPhone = maskPhone(senderPhone);

                // Tâche 3 : Masquage des données sensibles dans les logs
                log.info("🔍 DEBUG WEBHOOK: Processing messageId={} from={}", logSafe(messageId), logSafe(maskedPhone));

                if (!StringUtils.hasText(messageId)) {
                    log.warn("🔍 DEBUG WEBHOOK: Skipping message without id sellerId={}", sellerId);
                    continue;
                }

                String processedKey = "smarttijara:webhook:processed:" + messageId;
                if (Boolean.TRUE.equals(redisTemplate.hasKey(processedKey))) {
                    log.debug("🔍 DEBUG WEBHOOK: Message already processed messageId={}", logSafe(messageId));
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
                        EvolutionWebhookPayload.MessageContent msgContent = webhookMessage.message();
                        JsonNode rawWebhookMessage = resolveRawWebhookMessage(messageId, rawWebhookMessagesById);

                        if (fromMe) {
                            String merchantMessage = extractMessageText(msgContent);
                            if (!StringUtils.hasText(merchantMessage)) {
                                MediaMessageInfo merchantMedia = extractMediaMessage(msgContent, rawWebhookMessage);
                                if (merchantMedia != null) {
                                    merchantMessage = "image".equals(merchantMedia.messageType()) ? "Image message" : "Audio message";
                                }
                            }
                            if (!StringUtils.hasText(merchantMessage)) {
                                log.debug("🔍 DEBUG WEBHOOK: Skipping outgoing message without content messageId={}",
                                        logSafe(messageId));
                                continue;
                            }

                            conversationService.recordMerchantReply(sellerId, senderPhone, merchantMessage);
                            redisTemplate.opsForValue().set(processedKey, "1", WEBHOOK_IDEMPOTENCE_TTL);
                            continue;
                        }

                        MediaMessageInfo media = extractMediaMessage(msgContent, rawWebhookMessage);

                        java.util.Map<String, String> streamData = new java.util.HashMap<>();
                        streamData.put("messageId", messageId);
                        streamData.put("sellerId", sellerId.toString());
                        streamData.put("senderPhone", senderPhone);
                        streamData.put("remoteJid", remoteJid);
                        streamData.put("customerName", StringUtils.hasText(webhookMessage.pushName()) ? webhookMessage.pushName().trim() : "");

                        String messageTextForClassification;

                        if (media != null) {
                            streamData.put("messageType", media.messageType());
                            messageTextForClassification = media.messageType().equals("image") ? "Image message" : "Audio message";
                            streamData.put("lastMessage", messageTextForClassification);
                            if (StringUtils.hasText(media.mediaKey())) {
                                streamData.put("mediaKey", media.mediaKey());
                            }
                            streamData.put("messageJson", rawWebhookMessage != null ? rawWebhookMessage.toString() : "");
                            streamData.put("mimetype", defaultMimetypeIfBlank(media.messageType(), media.mimetype()));
                            if ("audio".equals(media.messageType())) {
                                streamData.put("seconds", media.seconds() != null ? media.seconds().toString() : "0");
                            }
                            if (!fromMe) {
                                log.info("🔍 DEBUG WEBHOOK: Publishing {} message to chat:events messageId={} mediaKey={} mimetype={}",
                                        logSafe(media.messageType()), logSafe(messageId), logSafe(media.mediaKey()),
                                        logSafe(media.mimetype()));
                            }
                        } else {
                            String messageText = extractMessageText(msgContent);
                            if (!StringUtils.hasText(messageText)) {
                                log.warn("🔍 DEBUG WEBHOOK: Empty message — msgContent is {} (conversation='{}', extendedText='{}', media='{}', unknownKeys={}) rawMessage={} for messageId={}",
                                        msgContent != null ? "present" : "null",
                                        logSafe(msgContent != null ? msgContent.conversation() : "N/A"),
                                        logSafe(msgContent != null && msgContent.extendedTextMessage() != null
                                                ? msgContent.extendedTextMessage().text()
                                                : "null"),
                                        logSafe(media != null ? media.mediaKey() : "null"),
                                        logSafe(msgContent != null ? msgContent.unknownKeys() : "N/A"),
                                        logSafe(rawWebhookMessage != null ? rawWebhookMessage.toString() : "null"),
                                        logSafe(messageId));
                                continue;
                            }
                            streamData.put("messageType", "text");
                            streamData.put("messageText", messageText);
                            streamData.put("lastMessage", messageText);
                            messageTextForClassification = messageText;
                            if (!fromMe) {
                                log.info("🔍 DEBUG WEBHOOK: Publishing text message to chat:events for messageId={} (text length={})",
                                        logSafe(messageId), messageText.length());
                            }
                        }

                        String conversationStatus = MessageClassifier.classify(messageTextForClassification);
                        streamData.put("conversationStatus", conversationStatus);
                        streamData.put("priorityDelta", String.valueOf(MessageClassifier.priorityDelta(conversationStatus)));

                        if (!fromMe) {
                            redisTemplate.opsForStream().add("chat:events", streamData);
                        }

                        redisTemplate.opsForValue().set(processedKey, "1", WEBHOOK_IDEMPOTENCE_TTL);
                    } finally {
                        redisTemplate.delete(processingKey);
                    }
                } catch (Exception exception) {
                    log.error("🔍 DEBUG WEBHOOK: Exception during processing for messageId={} sellerId={} error={}",
                            logSafe(messageId), sellerId, logSafe(exception.getMessage()));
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

    private static String logSafe(Object value) {
        return value == null ? null : LogSanitizer.sanitize(String.valueOf(value));
    }

    private static String extractSenderPhone(String remoteJid) {
        int atIndex = remoteJid.indexOf('@');
        String user = atIndex > 0 ? remoteJid.substring(0, atIndex) : remoteJid;
        int colonIndex = user.indexOf(':');
        if (colonIndex > 0) {
            user = user.substring(0, colonIndex);
        }
        return PhoneNormalizer.normalizeMoroccan(user);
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

    private static EvolutionWebhookPayload.AudioMessage extractAudioMessage(EvolutionWebhookPayload.MessageContent messageContent) {
        return messageContent != null ? messageContent.audioMessage() : null;
    }

    private static EvolutionWebhookPayload.ImageMessage extractImageMessage(EvolutionWebhookPayload.MessageContent messageContent) {
        return messageContent != null ? messageContent.imageMessage() : null;
    }

    private static MediaMessageInfo extractMediaMessage(
            EvolutionWebhookPayload.MessageContent messageContent,
            JsonNode rawWebhookMessage
    ) {
        EvolutionWebhookPayload.AudioMessage parsedAudio = extractAudioMessage(messageContent);
        JsonNode rawAudioNode = findMediaMessageNode(rawWebhookMessage != null ? rawWebhookMessage.path("message") : null, "audioMessage");

        if (parsedAudio != null || rawAudioNode != null) {
            String mediaKey = extractMediaKey(parsedAudio != null ? parsedAudio.mediaKey() : null, rawAudioNode);
            String mimetype = extractMimetype(parsedAudio != null ? parsedAudio.mimetype() : null, rawAudioNode);
            Integer seconds = extractSeconds(parsedAudio, rawAudioNode);
            return new MediaMessageInfo("audio", mediaKey, mimetype, seconds);
        }

        EvolutionWebhookPayload.ImageMessage parsedImage = extractImageMessage(messageContent);
        JsonNode rawImageNode = findMediaMessageNode(rawWebhookMessage != null ? rawWebhookMessage.path("message") : null, "imageMessage");

        if (parsedImage == null && rawImageNode == null) {
            return null;
        }

        String mediaKey = extractMediaKey(parsedImage != null ? parsedImage.mediaKey() : null, rawImageNode);
        String mimetype = extractMimetype(parsedImage != null ? parsedImage.mimetype() : null, rawImageNode);
        return new MediaMessageInfo("image", mediaKey, mimetype, null);
    }

    private static JsonNode findMediaMessageNode(JsonNode messageContainer, String mediaFieldName) {
        if (messageContainer == null || messageContainer.isNull() || messageContainer.isMissingNode()) {
            return null;
        }

        JsonNode directMedia = messageContainer.get(mediaFieldName);
        if (directMedia != null && !directMedia.isNull()) {
            return directMedia;
        }

        for (String wrapperField : List.of(
                "ephemeralMessage",
                "viewOnceMessage",
                "viewOnceMessageV2",
                "viewOnceMessageV2Extension"
        )) {
            JsonNode wrappedMessage = messageContainer.path(wrapperField).path("message");
            JsonNode nestedMedia = findMediaMessageNode(wrappedMessage, mediaFieldName);
            if (nestedMedia != null) {
                return nestedMedia;
            }
        }

        return null;
    }

    private static String extractMediaKey(String parsedMediaKey, JsonNode rawMediaNode) {
        if (StringUtils.hasText(parsedMediaKey)) {
            return parsedMediaKey;
        }
        if (rawMediaNode == null || rawMediaNode.isNull() || rawMediaNode.isMissingNode()) {
            return null;
        }

        JsonNode mediaKeyNode = rawMediaNode.get("mediaKey");
        if (mediaKeyNode == null || mediaKeyNode.isNull()) {
            return null;
        }
        if (mediaKeyNode.isTextual()) {
            return mediaKeyNode.asText();
        }

        JsonNode wrappedMediaKey = mediaKeyNode.get("mediaKey");
        if (wrappedMediaKey != null && wrappedMediaKey.isTextual()) {
            return wrappedMediaKey.asText();
        }

        return mediaKeyNode.toString();
    }

    private static String extractMimetype(String parsedMimetype, JsonNode rawMediaNode) {
        if (StringUtils.hasText(parsedMimetype)) {
            return parsedMimetype;
        }
        if (rawMediaNode == null || rawMediaNode.isNull() || rawMediaNode.isMissingNode()) {
            return null;
        }
        JsonNode mimetype = rawMediaNode.get("mimetype");
        return mimetype != null && mimetype.isTextual() ? mimetype.asText() : null;
    }

    private static Integer extractSeconds(EvolutionWebhookPayload.AudioMessage parsedAudio, JsonNode rawAudioNode) {
        if (parsedAudio != null && parsedAudio.seconds() != null) {
            return parsedAudio.seconds();
        }
        if (rawAudioNode == null || rawAudioNode.isNull() || rawAudioNode.isMissingNode()) {
            return null;
        }
        JsonNode seconds = rawAudioNode.get("seconds");
        return seconds != null && seconds.canConvertToInt() ? seconds.asInt() : null;
    }

    private static String defaultMimetypeIfBlank(String messageType, String mimetype) {
        if (StringUtils.hasText(mimetype)) {
            return mimetype;
        }
        return "image".equals(messageType) ? "image/jpeg" : "audio/ogg; codecs=opus";
    }

    private static Map<String, JsonNode> buildRawWebhookMessagesById(JsonNode rawWebhookNode) {
        Map<String, JsonNode> rawMessagesById = new HashMap<>();
        if (rawWebhookNode == null || rawWebhookNode.isNull() || rawWebhookNode.isMissingNode()) {
            return rawMessagesById;
        }

        JsonNode dataNode = rawWebhookNode.path("data");
        if (dataNode.isMissingNode() || dataNode.isNull()) {
            addRawWebhookMessage(rawMessagesById, rawWebhookNode);
            return rawMessagesById;
        }

        JsonNode rawMessages = dataNode.path("messages");
        if (rawMessages.isArray()) {
            for (JsonNode rawMessage : rawMessages) {
                addRawWebhookMessage(rawMessagesById, rawMessage);
            }
        }

        if (rawMessagesById.isEmpty()) {
            addRawWebhookMessage(rawMessagesById, dataNode);
        }

        return rawMessagesById;
    }

    private static void addRawWebhookMessage(Map<String, JsonNode> rawMessagesById, JsonNode rawWebhookMessage) {
        if (rawWebhookMessage == null || rawWebhookMessage.isNull() || rawWebhookMessage.isMissingNode()) {
            return;
        }

        String messageId = rawWebhookMessage.path("key").path("id").asText(null);
        if (StringUtils.hasText(messageId)) {
            rawMessagesById.put(messageId, rawWebhookMessage);
        }
    }

    private static JsonNode resolveRawWebhookMessage(String messageId, Map<String, JsonNode> rawWebhookMessagesById) {
        if (StringUtils.hasText(messageId)) {
            JsonNode rawMessage = rawWebhookMessagesById.get(messageId);
            if (rawMessage != null) {
                return rawMessage;
            }
        }

        if (rawWebhookMessagesById.size() == 1) {
            return rawWebhookMessagesById.values().iterator().next();
        }

        return null;
    }

    private String resolveStoreName(UUID sellerId) {
        String storeName = redisTemplate.opsForValue().get(SELLER_NAME_KEY_PREFIX + sellerId);
        return StringUtils.hasText(storeName) ? storeName.trim() : DEFAULT_STORE_NAME;
    }

    private record MediaMessageInfo(
            String messageType,
            String mediaKey,
            String mimetype,
            Integer seconds
    ) {
    }
}
