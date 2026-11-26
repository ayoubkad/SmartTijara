package com.smarttijara.webhook;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.common.LogSanitizer;
import com.smarttijara.common.PhoneNormalizer;
import com.smarttijara.conversation.RealtimeDiagnostics;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.util.StringUtils;

/** Pure parsing and classification helpers for Evolution API webhook JSON payloads. */
@Slf4j
final class EvolutionWebhookParser {
    private static final int WHATSAPP_DISCONNECT_STATUS_REASON = 428;
    private static final List<String> CONNECTION_FIELDS = List.of(
            "state", "connectionStatus", "connection_state", "status", "connection_status");
    private static final Set<String> CONNECTED_STATES = Set.of("open", "connected");
    private static final List<String> QR_EXPIRATION_FIELDS = List.of(
            "status", "state", "message", "reason", "statusReason");
    private static final List<String> QR_EXPIRATION_MARKERS = List.of(
            "qr_expired", "qrcode_expired", "qr code expired", "qrcode expired",
            "qr expiration", "qrcode expiration");

    private EvolutionWebhookParser() {}

    static boolean isMissing(JsonNode node) {
        return node == null || node.isNull() || node.isMissingNode();
    }

    static boolean isGroupOrBlankJid(String remoteJid) {
        return !StringUtils.hasText(remoteJid) || remoteJid.contains("@g.us");
    }

    static String logSafe(Object value) {
        return value == null ? null : LogSanitizer.sanitize(String.valueOf(value));
    }

    static String maskPhone(String phone) {
        if (!StringUtils.hasText(phone) || phone.length() < 4) {
            return "****";
        }
        return "****" + phone.substring(phone.length() - 4);
    }

    static String extractSenderPhone(String remoteJid) {
        int atIndex = remoteJid.indexOf('@');
        String user = atIndex > 0 ? remoteJid.substring(0, atIndex) : remoteJid;
        int colonIndex = user.indexOf(':');
        if (colonIndex > 0) {
            user = user.substring(0, colonIndex);
        }
        return PhoneNormalizer.normalizeMoroccan(user);
    }

    /** Provider IDs are opaque and only unique within the seller's WhatsApp integration. */
    static String webhookMessageScope(UUID sellerId, String messageId) {
        try {
            String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(messageId.getBytes(StandardCharsets.UTF_8)));
            return sellerId + ":WHATSAPP:" + digest;
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    static void markMessageTiming(String stage, UUID sellerId, EvolutionWebhookPayload payload, long epochMillis) {
        if (!isMessagesUpsertPayload(payload)) {
            return;
        }
        if (payload.data().messages() != null) {
            for (EvolutionWebhookPayload.WebhookMessage message : payload.data().messages()) {
                markSingleMessageTiming(stage, sellerId, message, epochMillis);
            }
            return;
        }
        if (payload.data().key() != null) {
            RealtimeDiagnostics.mark(stage, sellerId, payload.data().key().id(), epochMillis);
        }
    }

    private static boolean isMessagesUpsertPayload(EvolutionWebhookPayload payload) {
        if (!RealtimeDiagnostics.enabled()) {
            return false;
        }
        if (payload == null || payload.data() == null) {
            return false;
        }
        return "messages.upsert".equalsIgnoreCase(payload.event());
    }

    private static void markSingleMessageTiming(
            String stage, UUID sellerId, EvolutionWebhookPayload.WebhookMessage message, long epochMillis) {
        if (message != null && message.key() != null) {
            RealtimeDiagnostics.mark(stage, sellerId, message.key().id(), epochMillis);
        }
    }

    static List<EvolutionWebhookPayload.WebhookMessage> extractMessages(
            EvolutionWebhookPayload payload, ObjectMapper objectMapper) {
        EvolutionWebhookPayload.Data data = payload.data();
        if (data == null) {
            return List.of();
        }
        if (data.messages() != null) {
            return data.messages();
        }
        if (data.key() == null) {
            return List.of();
        }
        EvolutionWebhookPayload.MessageContent content = resolveMessageContent(data.message(), objectMapper);
        return List.of(new EvolutionWebhookPayload.WebhookMessage(data.key(), null, content, data.status()));
    }

    static EvolutionWebhookPayload.MessageContent resolveMessageContent(JsonNode messageNode, ObjectMapper objectMapper) {
        if (isMissing(messageNode) || messageNode.isTextual()) {
            return null;
        }
        if (!messageNode.isObject()) {
            log.warn("Unsupported Evolution message node type sellerId context type={}", messageNode.getNodeType());
            return null;
        }
        try {
            return objectMapper.treeToValue(messageNode, EvolutionWebhookPayload.MessageContent.class);
        } catch (Exception exception) {
            log.warn("Failed to map Evolution message object to MessageContent error={}",
                    logSafe(exception.getMessage()));
            return null;
        }
    }

    static String extractMessageText(EvolutionWebhookPayload.MessageContent messageContent) {
        if (messageContent == null) {
            return null;
        }
        if (StringUtils.hasText(messageContent.conversation())) {
            return messageContent.conversation().trim();
        }
        if (messageContent.extendedTextMessage() instanceof EvolutionWebhookPayload.ExtendedTextMessage extended
                && StringUtils.hasText(extended.text())) {
            return extended.text().trim();
        }
        return null;
    }

    static boolean isTerminalSessionAlert(String text) {
        if (!StringUtils.hasText(text)) {
            return false;
        }
        String normalized = text.toLowerCase(Locale.ROOT);
        return normalized.contains("limit reached") || normalized.contains("please login again");
    }

    static boolean isWhatsappConnection(JsonNode rawWebhookNode) {
        if (isMissing(rawWebhookNode)) {
            return false;
        }
        return isConnectionNode(rawWebhookNode) || isConnectionNode(rawWebhookNode.path("data"));
    }

    private static boolean isConnectionNode(JsonNode node) {
        if (isMissing(node)) {
            return false;
        }
        for (String field : CONNECTION_FIELDS) {
            if (hasConnectedFieldText(node.get(field))) {
                return true;
            }
        }
        return isTrueBooleanNode(node.get("connected"));
    }

    private static boolean hasConnectedFieldText(JsonNode valueNode) {
        if (valueNode == null || !valueNode.isTextual()) {
            return false;
        }
        return CONNECTED_STATES.contains(valueNode.asText().toLowerCase(Locale.ROOT));
    }

    static boolean isWhatsappDisconnection(JsonNode rawWebhookNode) {
        if (isMissing(rawWebhookNode)) {
            return false;
        }
        return isDisconnectionNode(rawWebhookNode) || isDisconnectionNode(rawWebhookNode.path("data"));
    }

    private static boolean isDisconnectionNode(JsonNode node) {
        if (isMissing(node)) {
            return false;
        }
        if (matchesTextField(node.get("status"), Set.of("close", "closed"))) {
            return true;
        }
        if (matchesTextField(node.get("state"), Set.of("close", "refused"))) {
            return true;
        }
        if (isDisconnectStatusReason(node.get("statusReason")) || isTrueBooleanNode(node.get("disconnected"))) {
            return true;
        }
        return matchesTextField(node.get("subEvent"), Set.of("logout"));
    }

    private static boolean matchesTextField(JsonNode fieldNode, Set<String> targets) {
        if (fieldNode == null || !fieldNode.isTextual()) {
            return false;
        }
        return targets.contains(fieldNode.asText().toLowerCase(Locale.ROOT));
    }

    private static boolean isTrueBooleanNode(JsonNode node) {
        return node != null && node.isBoolean() && node.asBoolean();
    }

    private static boolean isDisconnectStatusReason(JsonNode statusReasonNode) {
        if (isMissing(statusReasonNode)) {
            return false;
        }
        if (statusReasonNode.isIntegralNumber()) {
            return statusReasonNode.asInt() == WHATSAPP_DISCONNECT_STATUS_REASON;
        }
        if (!statusReasonNode.isTextual()) {
            return false;
        }
        try {
            return Integer.parseInt(statusReasonNode.asText().trim()) == WHATSAPP_DISCONNECT_STATUS_REASON;
        } catch (NumberFormatException ignored) {
            return false;
        }
    }

    static boolean isQrCodeExpirationEvent(JsonNode rawWebhookNode, JsonNode dataNode) {
        for (JsonNode node : new JsonNode[] {rawWebhookNode, dataNode, dataNode.path("qrcode")}) {
            if (!isMissing(node) && isQrExpiredNode(node)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isQrExpiredNode(JsonNode node) {
        if (isTrueBooleanNode(node.get("expired"))) {
            return true;
        }
        return QR_EXPIRATION_FIELDS.stream()
                .map(node::get)
                .anyMatch(EvolutionWebhookParser::hasQrExpirationMarker);
    }

    private static boolean hasQrExpirationMarker(JsonNode value) {
        if (value == null || !value.isTextual()) {
            return false;
        }
        String normalized = value.asText().toLowerCase(Locale.ROOT);
        return QR_EXPIRATION_MARKERS.stream().anyMatch(normalized::contains);
    }

    static Map<String, JsonNode> buildRawWebhookMessagesById(JsonNode rawWebhookNode) {
        Map<String, JsonNode> rawMessagesById = new HashMap<>();
        if (isMissing(rawWebhookNode)) {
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
        if (isMissing(rawWebhookMessage)) {
            return;
        }
        String messageId = rawWebhookMessage.path("key").path("id").asText(null);
        if (StringUtils.hasText(messageId)) {
            rawMessagesById.put(messageId, rawWebhookMessage);
        }
    }

    static JsonNode resolveRawWebhookMessage(String messageId, Map<String, JsonNode> rawWebhookMessagesById) {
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

    static Instant sourceOccurredAt(JsonNode rawMessage) {
        if (rawMessage == null) {
            return null;
        }
        JsonNode timestamp = rawMessage.path("messageTimestamp");
        String value = extractTimestampText(timestamp);
        if (!value.matches("[0-9]{1,12}")) {
            return null;
        }
        try {
            return Instant.ofEpochSecond(Long.parseLong(value));
        } catch (RuntimeException invalid) {
            return null;
        }
    }

    private static String extractTimestampText(JsonNode timestamp) {
        if (timestamp.isIntegralNumber() || timestamp.isTextual()) {
            return timestamp.asText();
        }
        return "";
    }
}
