package com.smarttijara.auth;

import com.fasterxml.jackson.core.JsonPointer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.WriterException;
import com.google.zxing.client.j2se.MatrixToImageWriter;
import com.google.zxing.qrcode.QRCodeWriter;
import com.smarttijara.auth.EvolutionOnboardingClient.InstanceConnectionState;
import com.smarttijara.exception.EvolutionApiException;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import javax.imageio.ImageIO;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.util.StringUtils;

@Slf4j(topic = "com.smarttijara.auth.EvolutionOnboardingClient")
final class EvolutionPayloadExtractor {
    private static final int QR_IMAGE_SIZE = 320;
    private static final List<String> STATE_FIELDS = List.of(
            "state", "connectionStatus", "connection_state", "status", "connection_status");
    private static final Set<String> CONNECTED_VALUES = Set.of("open", "connected");
    private static final Set<String> DISCONNECTED_VALUES = Set.of("close", "closed", "disconnected", "logout");
    private static final List<JsonPointer> QR_IMAGE_POINTERS = compilePointers(
            "/qrcode/base64", "/qrcode/qrOrCode", "/base64", "/qrOrCode",
            "/data/Qrcode", "/data/qrCode", "/data/qrcode", "/data/base64",
            "/response/qrcode/base64", "/response/base64");
    private static final JsonPointer LEGACY_QR_POINTER = JsonPointer.compile("/qrcode");
    private static final List<JsonPointer> QR_PAYLOAD_POINTERS = compilePointers(
            "/code", "/qrcode/code", "/qrcode/qrOrCode", "/qrOrCode",
            "/data/code", "/data/qrcode/code", "/response/code", "/response/qrcode/code", "/qrcode");
    private static final List<JsonPointer> ERROR_DETAIL_POINTERS = compilePointers(
            "/response/message", "/message", "/error", "/detail");

    private EvolutionPayloadExtractor() {}

    record ErrorDetailRequest(ObjectMapper mapper, ClientHttpResponse response, String fallback) {}

    record ErrorDetail(String text) {
        boolean indicatesAlreadyConnected() {
            if (!StringUtils.hasText(text)) return false;
            String lower = text.toLowerCase(Locale.ROOT);
            if (lower.contains("already connected") || lower.contains("already_connected")) return true;
            return lower.contains("open") || lower.contains("connected");
        }
    }

    private record QrPayload(String text) {}

    private static List<JsonPointer> compilePointers(String... expressions) {
        return java.util.Arrays.stream(expressions).map(JsonPointer::compile).toList();
    }

    static boolean isConnectedInstance(JsonNode responseBody) {
        for (JsonNode candidate : candidateNodes(responseBody)) {
            if (isConnectedNode(candidate)) return true;
        }
        return false;
    }

    static InstanceConnectionState extractConnectionState(JsonNode node) {
        for (JsonNode candidate : candidateNodes(node)) {
            InstanceConnectionState state = extractDirectConnectionState(candidate);
            if (state != InstanceConnectionState.UNKNOWN) return state;
        }
        return InstanceConnectionState.UNKNOWN;
    }

    private static List<JsonNode> candidateNodes(JsonNode root) {
        if (isAbsent(root)) return List.of();
        return List.of(
                root,
                root.path("instance"),
                root.path("data"),
                root.path("data").path("instance"),
                root.path("response"),
                root.path("response").path("instance")
        );
    }

    private static boolean isConnectedNode(JsonNode node) {
        if (isAbsent(node)) return false;
        if (hasConnectedField(node) || hasAlreadyConnectedMessage(node)) return true;
        JsonNode connectedNode = node.get("connected");
        return isBooleanTrue(connectedNode);
    }

    private static boolean hasConnectedField(JsonNode node) {
        for (String field : STATE_FIELDS) {
            JsonNode valueNode = node.get(field);
            if (isTextualValue(valueNode) && isConnectedText(valueNode.asText())) return true;
        }
        return false;
    }

    private static InstanceConnectionState extractDirectConnectionState(JsonNode node) {
        if (isAbsent(node)) return InstanceConnectionState.UNKNOWN;
        InstanceConnectionState fromField = classifyStateField(node);
        if (fromField != InstanceConnectionState.UNKNOWN) return fromField;
        JsonNode connectedNode = node.get("connected");
        if (connectedNode != null && connectedNode.isBoolean()) {
            return connectedNode.asBoolean() ? InstanceConnectionState.CONNECTED : InstanceConnectionState.DISCONNECTED;
        }
        return hasAlreadyConnectedMessage(node) ? InstanceConnectionState.CONNECTED : InstanceConnectionState.UNKNOWN;
    }

    private static InstanceConnectionState classifyStateField(JsonNode node) {
        for (String field : STATE_FIELDS) {
            JsonNode valueNode = node.get(field);
            if (!isTextualValue(valueNode)) continue;
            String value = valueNode.asText();
            if (isConnectedText(value)) return InstanceConnectionState.CONNECTED;
            if (isDisconnectedText(value)) return InstanceConnectionState.DISCONNECTED;
        }
        return InstanceConnectionState.UNKNOWN;
    }

    private static boolean hasAlreadyConnectedMessage(JsonNode node) {
        JsonNode messageNode = node.get("message");
        if (!isTextualValue(messageNode)) return false;
        String message = messageNode.asText().toLowerCase(Locale.ROOT);
        return message.contains("already connected") || message.contains("already_connected");
    }

    private static boolean isConnectedText(String value) {
        return CONNECTED_VALUES.contains(value.toLowerCase(Locale.ROOT));
    }

    private static boolean isDisconnectedText(String value) {
        return DISCONNECTED_VALUES.contains(value.toLowerCase(Locale.ROOT));
    }

    private static boolean isAbsent(JsonNode node) {
        return node == null || node.isNull() || node.isMissingNode();
    }

    private static boolean isTextualValue(JsonNode node) {
        return node != null && node.isTextual();
    }

    private static boolean isBooleanTrue(JsonNode node) {
        return node != null && node.isBoolean() && node.asBoolean();
    }

    static String extractQrCodeBase64(JsonNode responseBody) {
        String directImage = firstNormalizedQrImage(responseBody);
        if (directImage != null) return directImage;
        String legacyImage = normalizeQrImageBase64(extractText(responseBody, LEGACY_QR_POINTER));
        if (StringUtils.hasText(legacyImage)) return legacyImage;
        return firstRenderedQrPayload(responseBody);
    }

    private static String firstNormalizedQrImage(JsonNode responseBody) {
        for (JsonPointer pointer : QR_IMAGE_POINTERS) {
            String qrCode = normalizeQrImageBase64(extractText(responseBody, pointer));
            if (StringUtils.hasText(qrCode)) return qrCode;
        }
        return null;
    }

    private static String firstRenderedQrPayload(JsonNode responseBody) {
        for (JsonPointer pointer : QR_PAYLOAD_POINTERS) {
            String qrPayload = extractText(responseBody, pointer);
            if (StringUtils.hasText(qrPayload)) return renderQrPayloadAsBase64(new QrPayload(qrPayload));
        }
        return null;
    }

    private static String normalizeQrImageBase64(String value) {
        if (!StringUtils.hasText(value)) return null;
        String candidate = value.trim();
        int commaIndex = candidate.indexOf(',');
        if (hasDataImagePrefix(candidate) && commaIndex >= 0) {
            return candidate.substring(commaIndex + 1).trim();
        }
        return candidate.contains("@") ? null : candidate;
    }

    private static boolean hasDataImagePrefix(String candidate) {
        return candidate.regionMatches(true, 0, "data:image/", 0, "data:image/".length());
    }

    private static String renderQrPayloadAsBase64(QrPayload qrPayload) {
        try {
            BufferedImage image = MatrixToImageWriter.toBufferedImage(
                    new QRCodeWriter().encode(qrPayload.text(), BarcodeFormat.QR_CODE, QR_IMAGE_SIZE, QR_IMAGE_SIZE));
            ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
            ImageIO.write(image, "PNG", outputStream);
            return Base64.getEncoder().encodeToString(outputStream.toByteArray());
        } catch (WriterException | IOException exception) {
            throw new EvolutionApiException(HttpStatus.BAD_GATEWAY, "Failed to render WhatsApp QR code.");
        }
    }

    private static String extractText(JsonNode responseBody, JsonPointer pointer) {
        if (responseBody == null || responseBody.isNull()) return null;
        JsonNode node = responseBody.at(pointer);
        if (isAbsent(node)) return null;
        String value = node.asText(null);
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    static ErrorDetail extractErrorDetail(ErrorDetailRequest req) throws IOException {
        byte[] body = req.response().getBody().readAllBytes();
        if (body == null || body.length == 0) return new ErrorDetail(req.fallback());
        JsonNode json = tryParse(req.mapper(), body);
        String jsonDetail = extractJsonErrorDetail(json);
        if (jsonDetail != null) return new ErrorDetail(jsonDetail);
        String raw = new String(body, StandardCharsets.UTF_8).trim();
        return new ErrorDetail(StringUtils.hasText(raw) ? raw : req.fallback());
    }

    private static String extractJsonErrorDetail(JsonNode json) {
        if (json == null) return null;
        for (JsonPointer pointer : ERROR_DETAIL_POINTERS) {
            String detail = extractText(json, pointer);
            if (StringUtils.hasText(detail)) return detail;
        }
        return null;
    }

    private static JsonNode tryParse(ObjectMapper mapper, byte[] body) {
        try {
            return mapper.readTree(body);
        } catch (IOException exception) {
            log.debug("Unable to parse Evolution API error body as JSON.", exception);
            return null;
        }
    }
}
