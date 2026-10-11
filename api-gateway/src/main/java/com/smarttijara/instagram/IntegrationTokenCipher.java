package com.smarttijara.instagram;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

@Component
public class IntegrationTokenCipher {
    private final InstagramProperties properties;
    private final SecureRandom random = new SecureRandom();

    public IntegrationTokenCipher(InstagramProperties properties) { this.properties = properties; }

    public String encrypt(String token, String context) {
        byte[] nonce = new byte[12];
        random.nextBytes(nonce);
        byte[] encrypted = crypt(Cipher.ENCRYPT_MODE, token.getBytes(StandardCharsets.UTF_8), nonce, context);
        return "v1." + Base64.getEncoder().encodeToString(nonce) + "." + Base64.getEncoder().encodeToString(encrypted);
    }

    public String decrypt(String stored, String context) {
        try {
            String[] parts = stored.split("\\.");
            if (parts.length != 3 || !"v1".equals(parts[0])) throw new IllegalArgumentException();
            byte[] nonce = Base64.getDecoder().decode(parts[1]);
            if (nonce.length != 12) throw new IllegalArgumentException();
            return new String(crypt(Cipher.DECRYPT_MODE, Base64.getDecoder().decode(parts[2]), nonce, context), StandardCharsets.UTF_8);
        } catch (RuntimeException e) { throw new IllegalStateException("Integration credential is unavailable."); }
    }

    private byte[] crypt(int mode, byte[] data, byte[] nonce, String context) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, new SecretKeySpec(Base64.getDecoder().decode(properties.getEncryptionKey()), "AES"), new GCMParameterSpec(128, nonce));
            cipher.updateAAD(context.getBytes(StandardCharsets.UTF_8));
            return cipher.doFinal(data);
        } catch (Exception e) { throw new IllegalStateException("Integration credential encryption failed."); }
    }
}
