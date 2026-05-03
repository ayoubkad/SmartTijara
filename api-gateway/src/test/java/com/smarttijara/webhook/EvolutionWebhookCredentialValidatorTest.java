package com.smarttijara.webhook;

import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.TestPropertySource;

@SpringBootTest(classes = EvolutionWebhookCredentialValidator.class)
@EnableConfigurationProperties(com.smarttijara.config.EvolutionApiProperties.class)
@TestPropertySource(properties = {
        "smarttijara.evolution.base-url=http://evolution:8080",
        "smarttijara.evolution.api-key=expected-evolution-api-key",
        "smarttijara.evolution.webhook-secret=test-webhook-secret-32-bytes-minimum!!",
        "smarttijara.evolution.connect-timeout=1s",
        "smarttijara.evolution.read-timeout=1s",
        "smarttijara.evolution.webhook-gateway.auto-register-on-instance-provision=false",
        "smarttijara.evolution.webhook-gateway.public-base-url=http://localhost:8080",
})
class EvolutionWebhookCredentialValidatorTest {

    @Autowired
    private EvolutionWebhookCredentialValidator validator;

    @Test
    void acceptsApiKeyInPayload() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        EvolutionWebhookPayload payload = new EvolutionWebhookPayload(
                "messages.upsert", "inst", "expected-evolution-api-key", null);

        assertThat(validator.validate(request, payload)).isTrue();
    }

    @Test
    void acceptsApiKeyInHeaderWhenBodyMissing() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("apikey", "expected-evolution-api-key");

        assertThat(validator.validate(request, new EvolutionWebhookPayload(
                "messages.upsert", "inst", null, null))).isTrue();
    }

    @Test
    void acceptsApiKeyInXApiKeyHeaderWhenBodyMissing() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("x-api-key", "expected-evolution-api-key");

        assertThat(validator.validate(request, new EvolutionWebhookPayload(
                "messages.upsert", "inst", null, null))).isTrue();
    }

    @Test
    void acceptsWebhookSecretQueryParam() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setParameter(EvolutionWebhookCredentialValidator.WEBHOOK_SECRET_QUERY_PARAM,
                "test-webhook-secret-32-bytes-minimum!!");

        assertThat(validator.validate(request, new EvolutionWebhookPayload(
                "messages.upsert", "inst", null, null))).isTrue();
    }

    @Test
    void acceptsPlaintextWebhookSecretAsBearerWhenNotJwt() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer test-webhook-secret-32-bytes-minimum!!");

        assertThat(validator.validate(request, new EvolutionWebhookPayload(
                "messages.upsert", "inst", null, null))).isTrue();
    }

    @Test
    void rejectsWrongApiKey() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        EvolutionWebhookPayload payload = new EvolutionWebhookPayload(
                "messages.upsert", "inst", "wrong", null);

        assertThat(validator.validate(request, payload)).isFalse();
    }

    @Test
    void acceptsWebhookSecretHeader() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(EvolutionWebhookCredentialValidator.WEBHOOK_SECRET_HEADER,
                "test-webhook-secret-32-bytes-minimum!!");

        assertThat(validator.validate(request, new EvolutionWebhookPayload(
                "messages.upsert", "inst", null, null))).isTrue();
    }

    @Test
    void acceptsBearerJwtSignedWithWebhookSecret() throws Exception {
        String secret = "test-webhook-secret-32-bytes-minimum!!";
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .claim("app", "evolution")
                .claim("action", "webhook")
                .issueTime(Date.from(Instant.now()))
                .expirationTime(Date.from(Instant.now().plusSeconds(600)))
                .build();
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
        jwt.sign(new MACSigner(secret.getBytes(StandardCharsets.UTF_8)));

        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer " + jwt.serialize());

        assertThat(validator.validate(request, new EvolutionWebhookPayload(
                "messages.upsert", "inst", null, null))).isTrue();
    }
}
