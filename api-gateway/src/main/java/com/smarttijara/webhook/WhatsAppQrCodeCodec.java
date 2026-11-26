package com.smarttijara.webhook;

import com.fasterxml.jackson.databind.JsonNode;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.WriterException;
import com.google.zxing.client.j2se.MatrixToImageWriter;
import com.google.zxing.qrcode.QRCodeWriter;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Base64;
import java.util.List;
import javax.imageio.ImageIO;
import lombok.extern.slf4j.Slf4j;
import org.springframework.util.StringUtils;

/** Extracts and normalizes WhatsApp QR code payloads or raw pairing seeds into PNG base64 images. */
@Slf4j
final class WhatsAppQrCodeCodec {
    private static final int QR_IMAGE_SIZE = 320;
    private static final List<String> QRCODE_FIELDS = List.of(
            "base64", "image", "qrOrCode", "qrcode", "code", "pairingCode");

    private WhatsAppQrCodeCodec() {}

    static String extractQrCodeImageBase64(JsonNode rawWebhookNode) {
        String qrCode = extractQrCode(rawWebhookNode);
        if (!StringUtils.hasText(qrCode)) {
            return null;
        }
        return normalizeQrValueToImageBase64(qrCode);
    }

    private static String extractQrCode(JsonNode rawWebhookNode) {
        if (EvolutionWebhookParser.isMissing(rawWebhookNode)) {
            return null;
        }
        String qrCode = extractQrField(rawWebhookNode.path("data"));
        if (!StringUtils.hasText(qrCode)) {
            qrCode = extractQrField(rawWebhookNode);
        }
        return StringUtils.hasText(qrCode) ? qrCode.trim() : null;
    }

    private static String extractQrField(JsonNode node) {
        if (EvolutionWebhookParser.isMissing(node)) {
            return null;
        }
        for (String candidate : QRCODE_FIELDS) {
            String value = extractQrValue(node.get(candidate));
            if (StringUtils.hasText(value)) {
                return value;
            }
        }
        return null;
    }

    private static String extractQrValue(JsonNode valueNode) {
        if (EvolutionWebhookParser.isMissing(valueNode)) {
            return null;
        }
        if (valueNode.isTextual() || valueNode.isValueNode()) {
            return valueNode.asText();
        }
        if (valueNode.isArray()) {
            return extractFirstQrArrayElement(valueNode);
        }
        if (valueNode.isObject()) {
            return extractQrField(valueNode);
        }
        return null;
    }

    private static String extractFirstQrArrayElement(JsonNode arrayNode) {
        for (JsonNode element : arrayNode) {
            String nested = extractQrValue(element);
            if (StringUtils.hasText(nested)) {
                return nested;
            }
        }
        return null;
    }

    private static String normalizeQrValueToImageBase64(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        String candidate = stripImageDataUrlPrefix(value.trim());
        if (looksLikeImageBase64(candidate)) {
            return candidate;
        }
        return renderQrPayloadAsBase64(candidate);
    }

    private static String stripImageDataUrlPrefix(String candidate) {
        int commaIndex = candidate.indexOf(',');
        if (commaIndex < 0) {
            return candidate;
        }
        if (candidate.regionMatches(true, 0, "data:image/", 0, "data:image/".length())) {
            return candidate.substring(commaIndex + 1).trim();
        }
        return candidate;
    }

    private static boolean looksLikeImageBase64(String candidate) {
        try {
            byte[] decoded = Base64.getDecoder().decode(candidate);
            return isKnownImageHeader(decoded);
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    private static boolean isKnownImageHeader(byte[] decoded) {
        if (hasPrefix(decoded, (byte) 0x89, (byte) 0x50, (byte) 0x4E, (byte) 0x47)) {
            return true;
        }
        if (hasPrefix(decoded, (byte) 0xFF, (byte) 0xD8, (byte) 0xFF)) {
            return true;
        }
        return hasPrefix(decoded, (byte) 0x47, (byte) 0x49, (byte) 0x46)
                || hasPrefix(decoded, (byte) 0x52, (byte) 0x49, (byte) 0x46, (byte) 0x46);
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
                    new QRCodeWriter().encode(qrPayload, BarcodeFormat.QR_CODE, QR_IMAGE_SIZE, QR_IMAGE_SIZE));
            ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
            ImageIO.write(image, "PNG", outputStream);
            return Base64.getEncoder().encodeToString(outputStream.toByteArray());
        } catch (WriterException | IOException exception) {
            log.warn("Failed to render raw WhatsApp QR payload as image error={}",
                    EvolutionWebhookParser.logSafe(exception.getMessage()));
            return null;
        }
    }
}
