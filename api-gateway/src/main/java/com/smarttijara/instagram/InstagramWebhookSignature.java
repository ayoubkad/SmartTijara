package com.smarttijara.instagram;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

@Component
public class InstagramWebhookSignature {
    private final InstagramProperties properties;
    public InstagramWebhookSignature(InstagramProperties properties) { this.properties = properties; }
    public boolean valid(byte[] exactBody, String signature) {
        if (!properties.isEnabled() || properties.getWebhookAppSecret().isBlank()
                || signature == null || !signature.matches("sha256=[0-9a-fA-F]{64}")) return false;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(properties.getWebhookAppSecret().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return MessageDigest.isEqual(mac.doFinal(exactBody), HexFormat.of().parseHex(signature.substring(7)));
        } catch (Exception e) { return false; }
    }
}
