package com.smarttijara.webhook;

import com.fasterxml.jackson.databind.JsonNode;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.WriterException;
import com.google.zxing.client.j2se.MatrixToImageWriter;
import com.google.zxing.qrcode.QRCodeWriter;
import com.smarttijara.auth.Seller;
import com.smarttijara.auth.SellerRepository;
import com.smarttijara.common.LogSanitizer;
import com.smarttijara.common.PhoneNormalizer;
import com.smarttijara.conversation.ConversationService;
import com.smarttijara.conversation.MessageClassifier;
import com.smarttijara.notification.SmsNotificationService;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Duration;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.imageio.ImageIO;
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
    /** Covers several Evolution QR rotations (~20s each) before Redis expiry. */
    private static final Duration WHATSAPP_QRCODE_TTL = Duration.ofSeconds(120);
    private static final Duration WHATSAPP_QRCODE_ALERT_TTL = Duration.ofMinutes(30);
    private static final String SELLER_NAME_KEY_PREFIX = "smarttijara:seller:name:";
    private static final String DASHBOARD_OVERVIEW_CACHE_KEY_PREFIX = "smarttijara:dashboard:overview:";
    private static final String WHATSAPP_STATUS_KEY_PREFIX = "smarttijara:wa:status:";
    private static final String WHATSAPP_SETTINGS_STATUS_CACHE_KEY_PREFIX = "smarttijara:whatsapp:status:";
    private static final String WHATSAPP_QRCODE_KEY_PREFIX = "smarttijara:wa:qr:";
    private static final String WHATSAPP_LEGACY_QRCODE_KEY_PREFIX = "smarttijara:whatsapp:qrcode:";
    private static final String WHATSAPP_QRCODE_ALERT_KEY_PREFIX = "smarttijara:whatsapp:qrcode:alerted:";
    private static final int WHATSAPP_DISCONNECT_STATUS_REASON = 428;
    private static final int QR_IMAGE_SIZE = 320;
    private static final List<String> QRCODE_FIELDS = List.of(
            "base64", "image", "qrOrCode", "qrcode", "code", "pairingCode");
    private static final String DEFAULT_STORE_NAME = "المتجر";
    private static final String FALLBACK_SMS_MESSAGE =
            "Alerte SmartTijara : Votre assistant IA est en pause suite à une déconnexion WhatsApp. "
                    + "Rendez-vous sur votre tableau de bord pour scanner le nouveau QR code.";

    private final StringRedisTemplate redisTemplate;
    private final EvolutionApiService evolutionApiService;
    private final ConversationService conversationService;
    private final SellerRepository sellerRepository;
    private final SmsNotificationService smsNotificationService;
    private final WhatsAppRedisStatePublisher whatsAppRedisStatePublisher;

    @Async("webhookExecutor")
    public void processIncomingMessage(UUID sellerId, EvolutionWebhookPayload payload) {
        processIncomingMessage(sellerId, payload, null);
    }

    @Async("webhookExecutor")
    public void processIncomingMessage(UUID sellerId, EvolutionWebhookPayload payload, JsonNode rawWebhookNode) {
        MDC.put("sellerId", sellerId.toString());
        try {
            if (payload == null) {
                log.warn("🔍 DEBUG WEBHOOK: Ignoring null payload for sellerId={}", sellerId);
                return;
            }

            // Tâche 2 : Filtrer les logs inutiles - ne logger succinctement que les événements non traités
            if ("qrcode.updated".equalsIgnoreCase(payload.event())) {
                handleQrCodeUpdated(sellerId, rawWebhookNode);
                return;
            }
            if ("connection.update".equalsIgnoreCase(payload.event())) {
                handleConnectionUpdate(sellerId, rawWebhookNode);
                return;
            }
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
                            invalidateDashboardOverviewCache(sellerId);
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
                            log.info("🔍 DEBUG WEBHOOK: Publishing {} message to chat:events messageId={} mediaKey={} mimetype={}",
                                    logSafe(media.messageType()), logSafe(messageId), logSafe(media.mediaKey()),
                                    logSafe(media.mimetype()));
                        } else {
                            String messageText = extractMessageText(msgContent);
                            if (!StringUtils.hasText(messageText)) {
                                log.warn("🔍 DEBUG WEBHOOK: Empty message — msgContent is {} (conversation='{}', extendedText='{}', unknownKeys={}) rawMessage={} for messageId={}",
                                        msgContent != null ? "present" : "null",
                                        logSafe(msgContent != null ? msgContent.conversation() : "N/A"),
                                        logSafe(msgContent != null && msgContent.extendedTextMessage() != null
                                                ? msgContent.extendedTextMessage().text()
                                                : "null"),
                                        logSafe(msgContent != null ? msgContent.unknownKeys() : "N/A"),
                                        logSafe(rawWebhookMessage != null ? rawWebhookMessage.toString() : "null"),
                                        logSafe(messageId));
                                continue;
                            }
                            streamData.put("messageType", "text");
                            streamData.put("messageText", messageText);
                            streamData.put("lastMessage", messageText);
                            messageTextForClassification = messageText;
                            log.info("🔍 DEBUG WEBHOOK: Publishing text message to chat:events for messageId={} (text length={})",
                                    logSafe(messageId), messageText.length());
                        }

                        String conversationStatus = MessageClassifier.classify(messageTextForClassification);
                        streamData.put("conversationStatus", conversationStatus);
                        streamData.put("priorityDelta", String.valueOf(MessageClassifier.priorityDelta(conversationStatus)));

                        redisTemplate.opsForStream().add("chat:events", streamData);
                        invalidateDashboardOverviewCache(sellerId);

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

    private void invalidateDashboardOverviewCache(UUID sellerId) {
        try {
            redisTemplate.delete(DASHBOARD_OVERVIEW_CACHE_KEY_PREFIX + sellerId);
        } catch (Exception exception) {
            log.warn("Failed to invalidate dashboard overview cache sellerId={} error={}",
                    sellerId,
                    logSafe(exception.getMessage()));
        }
    }

    private void handleConnectionUpdate(UUID sellerId, JsonNode rawWebhookNode) {
        if (isWhatsappConnection(rawWebhookNode)) {
            markWhatsappConnected(sellerId);
            return;
        }

        if (!isWhatsappDisconnection(rawWebhookNode)) {
            log.debug("connection.update without disconnection signal sellerId={}", sellerId);
            return;
        }

        markWhatsappDisconnected(sellerId);
    }

    private void markWhatsappConnected(UUID sellerId) {
        try {
            redisTemplate.execute(new org.springframework.data.redis.core.SessionCallback<java.util.List<Object>>() {
                @Override
                @SuppressWarnings("unchecked")
                public java.util.List<Object> execute(org.springframework.data.redis.core.RedisOperations operations) throws org.springframework.dao.DataAccessException {
                    operations.multi();
                    operations.opsForValue().set(
                            WHATSAPP_STATUS_KEY_PREFIX + sellerId,
                            WhatsAppRedisStatePublisher.STATUS_READY);
                    operations.delete(WHATSAPP_QRCODE_KEY_PREFIX + sellerId);
                    operations.delete(WHATSAPP_LEGACY_QRCODE_KEY_PREFIX + sellerId);
                    operations.delete(DASHBOARD_OVERVIEW_CACHE_KEY_PREFIX + sellerId);
                    operations.delete(WHATSAPP_SETTINGS_STATUS_CACHE_KEY_PREFIX + sellerId);
                    return operations.exec();
                }
            });
            whatsAppRedisStatePublisher.publishStateChange(sellerId, "connection.connected");
            log.info("WhatsApp connected successfully sellerId={}", sellerId);
        } catch (Exception exception) {
            log.warn("Failed to mark WhatsApp connected sellerId={} error={}",
                    sellerId,
                    logSafe(exception.getMessage()));
        }
    }

    private static boolean isWhatsappConnection(JsonNode rawWebhookNode) {
        if (rawWebhookNode == null || rawWebhookNode.isNull() || rawWebhookNode.isMissingNode()) {
            return false;
        }
        if (isConnectionNode(rawWebhookNode)) {
            return true;
        }
        return isConnectionNode(rawWebhookNode.path("data"));
    }

    private static boolean isConnectionNode(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return false;
        }

        JsonNode stateNode = node.get("state");
        if (stateNode != null && stateNode.isTextual()) {
            String state = stateNode.asText();
            if ("open".equalsIgnoreCase(state) || "CONNECTED".equalsIgnoreCase(state)) {
                return true;
            }
        }
        return false;
    }

    private void markWhatsappDisconnected(UUID sellerId) {
        try {
            redisTemplate.execute(new org.springframework.data.redis.core.SessionCallback<java.util.List<Object>>() {
                @Override
                @SuppressWarnings("unchecked")
                public java.util.List<Object> execute(org.springframework.data.redis.core.RedisOperations operations) throws org.springframework.dao.DataAccessException {
                    operations.multi();
                    operations.opsForValue().set(
                            WHATSAPP_STATUS_KEY_PREFIX + sellerId,
                            WhatsAppRedisStatePublisher.STATUS_DISCONNECTED);
                    operations.delete(DASHBOARD_OVERVIEW_CACHE_KEY_PREFIX + sellerId);
                    operations.delete(WHATSAPP_SETTINGS_STATUS_CACHE_KEY_PREFIX + sellerId);
                    return operations.exec();
                }
            });
            whatsAppRedisStatePublisher.publishStateChange(sellerId, "connection.disconnected");
            log.info("WhatsApp disconnected (manual or forced logout) sellerId={}", sellerId);
        } catch (Exception exception) {
            log.warn("Failed to mark WhatsApp disconnected sellerId={} error={}",
                    sellerId,
                    logSafe(exception.getMessage()));
        }
    }

    private static boolean isWhatsappDisconnection(JsonNode rawWebhookNode) {
        if (rawWebhookNode == null || rawWebhookNode.isNull() || rawWebhookNode.isMissingNode()) {
            return false;
        }
        if (isDisconnectionNode(rawWebhookNode)) {
            return true;
        }
        return isDisconnectionNode(rawWebhookNode.path("data"));
    }

    private static boolean isDisconnectionNode(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return false;
        }

        JsonNode statusNode = node.get("status");
        if (statusNode != null && statusNode.isTextual()) {
            String status = statusNode.asText();
            if ("CLOSE".equalsIgnoreCase(status) || "closed".equalsIgnoreCase(status)) {
                return true;
            }
        }

        JsonNode stateNode = node.get("state");
        if (stateNode != null && stateNode.isTextual()) {
            String state = stateNode.asText();
            if ("close".equalsIgnoreCase(state) || "refused".equalsIgnoreCase(state)) {
                return true;
            }
        }

        if (isDisconnectStatusReason(node.get("statusReason"))) {
            return true;
        }

        JsonNode disconnectedNode = node.get("disconnected");
        if (disconnectedNode != null && disconnectedNode.isBoolean() && disconnectedNode.asBoolean()) {
            return true;
        }

        JsonNode subEventNode = node.get("subEvent");
        return subEventNode != null
                && subEventNode.isTextual()
                && "logout".equalsIgnoreCase(subEventNode.asText());
    }

    private static boolean isDisconnectStatusReason(JsonNode statusReasonNode) {
        if (statusReasonNode == null || statusReasonNode.isNull() || statusReasonNode.isMissingNode()) {
            return false;
        }
        if (statusReasonNode.isIntegralNumber()) {
            return statusReasonNode.asInt() == WHATSAPP_DISCONNECT_STATUS_REASON;
        }
        if (statusReasonNode.isTextual()) {
            try {
                return Integer.parseInt(statusReasonNode.asText().trim()) == WHATSAPP_DISCONNECT_STATUS_REASON;
            } catch (NumberFormatException ignored) {
                return false;
            }
        }
        return false;
    }

    private void handleQrCodeUpdated(UUID sellerId, JsonNode rawWebhookNode) {
        if (rawWebhookNode == null || rawWebhookNode.isNull() || rawWebhookNode.isMissingNode()) {
            log.warn("qrcode.updated received without raw payload sellerId={}", sellerId);
            return;
        }

        JsonNode dataNode = rawWebhookNode.path("data");

        if (dataNode.has("statusCode") && dataNode.get("statusCode").asInt() >= 400) {
            log.warn("Evolution API returned error payload for qrcode.updated event sellerId={} statusCode={} message={}",
                    sellerId,
                    dataNode.get("statusCode").asInt(),
                    dataNode.path("message").asText("Unknown error"));
            return;
        }

        String qrCodeBase64 = extractQrCodeImageBase64(rawWebhookNode);
        if (!StringUtils.hasText(qrCodeBase64)) {
            log.warn("qrcode.updated missing usable QR payload sellerId={}", sellerId);
            return;
        }

        try {
            storeQrCodeAtomically(sellerId, qrCodeBase64.trim());
            whatsAppRedisStatePublisher.recordQrUpdated(sellerId);
            log.info("WhatsApp QR code stored sellerId={} key={} ttlSeconds={}",
                    sellerId,
                    WHATSAPP_QRCODE_KEY_PREFIX + sellerId,
                    WHATSAPP_QRCODE_TTL.toSeconds());
        } catch (Exception exception) {
            log.warn("Failed to store WhatsApp QR code sellerId={} error={}",
                    sellerId,
                    logSafe(exception.getMessage()));
            return;
        }

        triggerFallbackSmsIfNeeded(sellerId);
    }

    private void storeQrCodeAtomically(UUID sellerId, String qrCodeBase64) {
        redisTemplate.execute(new org.springframework.data.redis.core.SessionCallback<java.util.List<Object>>() {
            @Override
            @SuppressWarnings("unchecked")
            public java.util.List<Object> execute(org.springframework.data.redis.core.RedisOperations operations)
                    throws org.springframework.dao.DataAccessException {
                operations.multi();
                operations.opsForValue().set(
                        WHATSAPP_STATUS_KEY_PREFIX + sellerId,
                        WhatsAppRedisStatePublisher.STATUS_AWAITING_SCAN);
                operations.opsForValue().set(
                        WHATSAPP_QRCODE_KEY_PREFIX + sellerId,
                        qrCodeBase64,
                        WHATSAPP_QRCODE_TTL);
                operations.delete(WHATSAPP_LEGACY_QRCODE_KEY_PREFIX + sellerId);
                operations.delete(DASHBOARD_OVERVIEW_CACHE_KEY_PREFIX + sellerId);
                operations.delete(WHATSAPP_SETTINGS_STATUS_CACHE_KEY_PREFIX + sellerId);
                return operations.exec();
            }
        });
    }

    private void triggerFallbackSmsIfNeeded(UUID sellerId) {
        Boolean firstAlert = null;
        try {
            firstAlert = redisTemplate.opsForValue()
                    .setIfAbsent(WHATSAPP_QRCODE_ALERT_KEY_PREFIX + sellerId, "1", WHATSAPP_QRCODE_ALERT_TTL);
        } catch (Exception exception) {
            log.warn("Failed to set WhatsApp QR alert flag sellerId={} error={}",
                    sellerId,
                    logSafe(exception.getMessage()));
        }

        if (firstAlert != null && !firstAlert) {
            return;
        }

        String sellerPhone = resolveSellerPhone(sellerId);
        if (!StringUtils.hasText(sellerPhone)) {
            log.warn("Skipping fallback SMS because seller phone is missing sellerId={}", sellerId);
            return;
        }

        smsNotificationService.sendFallbackSms(sellerPhone, FALLBACK_SMS_MESSAGE);
    }

    private String resolveSellerPhone(UUID sellerId) {
        try {
            return sellerRepository.findById(sellerId)
                    .map(Seller::getPersonalPhone)
                    .map(PhoneNormalizer::normalizeMoroccan)
                    .filter(StringUtils::hasText)
                    .orElse(null);
        } catch (Exception exception) {
            log.warn("Failed to resolve seller phone sellerId={} error={}",
                    sellerId,
                    logSafe(exception.getMessage()));
            return null;
        }
    }

    private static String extractQrCodeImageBase64(JsonNode rawWebhookNode) {
        String qrCode = extractQrCode(rawWebhookNode);
        if (!StringUtils.hasText(qrCode)) {
            return null;
        }
        return normalizeQrValueToImageBase64(qrCode);
    }

    private static String extractQrCode(JsonNode rawWebhookNode) {
        if (rawWebhookNode == null || rawWebhookNode.isNull() || rawWebhookNode.isMissingNode()) {
            return null;
        }

        JsonNode dataNode = rawWebhookNode.path("data");
        String qrCode = extractQrField(dataNode, QRCODE_FIELDS);
        if (!StringUtils.hasText(qrCode)) {
            qrCode = extractQrField(rawWebhookNode, QRCODE_FIELDS);
        }

        return StringUtils.hasText(qrCode) ? qrCode.trim() : null;
    }

    private static String extractQrField(JsonNode node, List<String> candidates) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return null;
        }

        for (String candidate : candidates) {
            JsonNode valueNode = node.get(candidate);
            String value = extractQrValue(valueNode);
            if (StringUtils.hasText(value)) {
                return value;
            }
        }

        return null;
    }

    private static String extractQrValue(JsonNode valueNode) {
        if (valueNode == null || valueNode.isNull() || valueNode.isMissingNode()) {
            return null;
        }
        if (valueNode.isTextual() || valueNode.isValueNode()) {
            return valueNode.asText();
        }
        if (valueNode.isArray()) {
            for (JsonNode element : valueNode) {
                String nested = extractQrValue(element);
                if (StringUtils.hasText(nested)) {
                    return nested;
                }
            }
            return null;
        }
        if (valueNode.isObject()) {
            for (String nestedField : QRCODE_FIELDS) {
                String nested = extractQrValue(valueNode.get(nestedField));
                if (StringUtils.hasText(nested)) {
                    return nested;
                }
            }
        }
        return null;
    }

    private static String normalizeQrValueToImageBase64(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }

        String candidate = value.trim();
        int commaIndex = candidate.indexOf(',');
        if (candidate.regionMatches(true, 0, "data:image/", 0, "data:image/".length()) && commaIndex >= 0) {
            candidate = candidate.substring(commaIndex + 1).trim();
        }

        if (looksLikeImageBase64(candidate)) {
            return candidate;
        }

        return renderQrPayloadAsBase64(candidate);
    }

    private static boolean looksLikeImageBase64(String candidate) {
        try {
            byte[] decoded = Base64.getDecoder().decode(candidate);
            return hasPrefix(decoded, (byte) 0x89, (byte) 0x50, (byte) 0x4E, (byte) 0x47)
                    || hasPrefix(decoded, (byte) 0xFF, (byte) 0xD8, (byte) 0xFF)
                    || hasPrefix(decoded, (byte) 0x47, (byte) 0x49, (byte) 0x46)
                    || hasPrefix(decoded, (byte) 0x52, (byte) 0x49, (byte) 0x46, (byte) 0x46);
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    private static boolean hasPrefix(byte[] value, byte... prefix) {
        if (value.length < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if (value[i] != prefix[i]) {
                return false;
            }
        }
        return true;
    }

    private static String renderQrPayloadAsBase64(String qrPayload) {
        try {
            BufferedImage image = MatrixToImageWriter.toBufferedImage(
                    new QRCodeWriter().encode(qrPayload, BarcodeFormat.QR_CODE, QR_IMAGE_SIZE, QR_IMAGE_SIZE)
            );
            ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
            ImageIO.write(image, "PNG", outputStream);
            return Base64.getEncoder().encodeToString(outputStream.toByteArray());
        } catch (WriterException | IOException exception) {
            log.warn("Failed to render raw WhatsApp QR payload as image error={}", logSafe(exception.getMessage()));
            return null;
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
