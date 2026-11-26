package com.smarttijara.instagram;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

class InstagramSecurityTest {
    @Test
    void credentialsUseRandomNoncesAndCannotBeMovedBetweenSellersOrAccounts() {
        var cipher = new IntegrationTokenCipher(properties());
        String context = UUID.randomUUID() + ":INSTAGRAM:17841401";
        String first = cipher.encrypt("test-access-token", context);
        String second = cipher.encrypt("test-access-token", context);

        assertThat(first).startsWith("v1.").doesNotContain("test-access-token").isNotEqualTo(second);
        assertThat(cipher.decrypt(first, context)).isEqualTo("test-access-token");
        assertThatThrownBy(() -> cipher.decrypt(first, UUID.randomUUID() + ":INSTAGRAM:17841401"))
                .isInstanceOf(IllegalStateException.class).hasMessage("Integration credential is unavailable.");
        assertThatThrownBy(() -> cipher.decrypt(first, context.replace("17841401", "17841402")))
                .isInstanceOf(IllegalStateException.class);
        String[] pieces = first.split("\\.");
        byte[] ciphertext = Base64.getDecoder().decode(pieces[2]);
        ciphertext[0] ^= 1;
        String tampered = pieces[0] + "." + pieces[1] + "." + Base64.getEncoder().encodeToString(ciphertext);
        assertThatThrownBy(() -> cipher.decrypt(tampered, context)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    @SuppressWarnings("unchecked")
    void oauthStateIsSellerBoundHasTtlAndCanOnlyBeConsumedOnce() {
        var redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        var store = new InstagramOAuthStateStore(redis);
        UUID seller = UUID.randomUUID();
        String state = store.issue(seller, 7);
        assertThat(state).matches("[A-Za-z0-9_-]{43}");
        assertThat(InstagramOAuthStateStore.key(state)).doesNotContain(state);
        verify(values).set(InstagramOAuthStateStore.key(state), seller + ":7", Duration.ofMinutes(10));
        when(values.getAndDelete(InstagramOAuthStateStore.key(state))).thenReturn(seller + ":7", null);

        assertThat(store.consume(state, state)).isEqualTo(new InstagramOAuthStateStore.Binding(seller, 7));
        assertThatThrownBy(() -> store.consume(state, state)).isInstanceOf(InstagramApiClient.ConnectionFailure.class);
        verify(values, times(2)).getAndDelete(InstagramOAuthStateStore.key(state));
    }

    @Test
    @SuppressWarnings("unchecked")
    void mismatchedBrowserOrMalformedStateCannotConsumeAnotherLogin() {
        var redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        var store = new InstagramOAuthStateStore(redis);
        String state = "a".repeat(43);
        for (String cookie : new String[] {null, "b".repeat(43), "short"}) {
            assertThatThrownBy(() -> store.consume(state, cookie)).isInstanceOf(InstagramApiClient.ConnectionFailure.class);
        }
        assertThatThrownBy(() -> store.consume("../invalid", state)).isInstanceOf(InstagramApiClient.ConnectionFailure.class);
        verifyNoInteractions(values);
    }

    @Test
    @SuppressWarnings("unchecked")
    void unifiedStateRetainsItsServerSideModeInsteadOfBecomingLegacy() {
        var redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        var store = new InstagramOAuthStateStore(redis);
        String state = "a".repeat(43);
        UUID seller = UUID.randomUUID();
        when(values.getAndDelete(InstagramOAuthStateStore.key(state))).thenReturn(seller + ":7:UNIFIED_LOGIN");
        assertThat(store.consume(state, state).toString()).contains("mode=UNIFIED_LOGIN");
    }

    @Test
    void webhookSignatureAuthenticatesExactBytesWithParentAppSecret() throws Exception {
        var properties = properties();
        properties.setClientSecret("different-oauth-product-secret");
        var signature = new InstagramWebhookSignature(properties);
        byte[] body = "{\"object\":\"instagram\", \"entry\":[]}".getBytes(StandardCharsets.UTF_8);
        String signed = sign(body, properties.getWebhookAppSecret());
        assertThat(signature.valid(body, signed)).isTrue();
        assertThat(signature.valid(body, signed.toUpperCase().replace("SHA256", "sha256"))).isTrue();
        assertThat(signature.valid("{\"object\":\"instagram\",\"entry\":[]}".getBytes(StandardCharsets.UTF_8), signed)).isFalse();
        assertThat(signature.valid(body, sign(body, properties.getClientSecret()))).isFalse();
        assertThat(signature.valid(body, null)).isFalse();
        assertThat(signature.valid(body, "sha1=" + "a".repeat(40))).isFalse();
        assertThat(signature.valid(body, "sha256=not-hex")).isFalse();
        properties.setEnabled(false);
        assertThat(signature.valid(body, signed)).isFalse();
    }

    @Test
    void enabledConfigurationFailsClosedOnMissingVersionAndUnsafeRedirects() {
        var properties = properties();
        properties.validate();
        properties.setApiVersion("");
        assertThatThrownBy(properties::validate).isInstanceOf(IllegalStateException.class);
        properties.setEnabled(false);
        properties.validate();
        for (String uri : new String[] {
                "http://merchant.example/api/integrations/instagram/callback",
                "https://merchant.example/api/integrations/instagram/callback?next=https://other.example",
                "https://user:pass@merchant.example/api/integrations/instagram/callback",
                "https://merchant.example/callback",
                "https://merchant.example/api/integrations/instagram/callback#fragment"}) {
            assertThatThrownBy(() -> InstagramProperties.validateUri(uri, "/api/integrations/instagram/callback"))
                    .isInstanceOf(IllegalStateException.class);
        }
        InstagramProperties.validateUri("http://localhost:8080/api/integrations/instagram/callback", "/api/integrations/instagram/callback");
    }

    static InstagramProperties properties() {
        var value = new InstagramProperties();
        value.setEnabled(true);
        value.setClientId("1077109891836051");
        value.setClientSecret("test-oauth-secret");
        value.setWebhookAppSecret("test-parent-app-secret");
        value.setWebhookVerifyToken("test-verify-token");
        value.setEncryptionKey(Base64.getEncoder().encodeToString(new byte[32]));
        value.setRedirectUri("https://merchant.example/api/integrations/instagram/callback");
        value.setSettingsUri("https://merchant.example/dashboard/settings");
        value.setApiVersion("v26.0");
        return value;
    }

    static String sign(byte[] body, String secret) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return "sha256=" + HexFormat.of().formatHex(mac.doFinal(body));
    }
}
