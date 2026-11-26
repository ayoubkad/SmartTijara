package com.smarttijara.webhook;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.conversation.RealtimeDiagnostics;
import java.time.Instant;
import org.mockito.ArgumentCaptor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = EvolutionWebhookController.class, properties = {
        "smarttijara.security.jwt.secret=test-secret-test-secret-test-secret-test-secret",
        "smarttijara.security.internal-api.secret=test-internal-secret-test-internal-secret",
        "smarttijara.evolution.api-key=fc-local-change-me",
        "smarttijara.evolution.webhook-secret=MySecretWebhookKey123"
})
@org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc(addFilters = false)
class EvolutionWebhookControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private org.springframework.data.redis.core.StringRedisTemplate stringRedisTemplate;
 
    @MockBean
    private com.smarttijara.config.EvolutionApiProperties evolutionApiProperties;
 
    @MockBean
    private com.smarttijara.exception.ApiProblemFactory apiProblemFactory;

    @MockBean
    private com.smarttijara.security.ApiProblemResponseWriter apiProblemResponseWriter;

    @MockBean
    private com.smarttijara.security.JwtUtils jwtUtils;

    @MockBean
    private com.smarttijara.security.PublicRouteMatcher publicRouteMatcher;

    @MockBean
    private com.smarttijara.config.GatewaySecurityProperties gatewaySecurityProperties;

    @MockBean
    private io.micrometer.core.instrument.MeterRegistry meterRegistry;

    @MockBean
    private com.smarttijara.config.RateLimitProperties rateLimitProperties;

    @MockBean
    private com.smarttijara.security.SellerPlanResolver sellerPlanResolver;

    @MockBean
    private java.time.Clock clock;

    @MockBean
    private com.smarttijara.auth.SellerRepository sellerRepository;

    @MockBean
    private org.springframework.data.jpa.mapping.JpaMetamodelMappingContext jpaMappingContext;

    @MockBean
    private MessageProcessingService messageProcessingService;

    @MockBean
    private EvolutionWebhookCredentialValidator webhookCredentialValidator;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void acceptsMalformedUndefinedPayloadsAndSanitizesToNull() throws Exception {
        UUID sellerId = UUID.randomUUID();
        when(webhookCredentialValidator.validate(any(), any())).thenReturn(true);

        String malformedJson = """
                {
                  "event": "connection.update",
                  "data": {
                    "wuid": undefined,
                    "profileName": undefined
                  }
                }
                """;

        mockMvc.perform(post("/api/chat/webhook/" + sellerId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(malformedJson))
                .andExpect(status().isOk());

        verify(messageProcessingService).processIncomingMessage(any(), any(), any(), any(Instant.class));
    }

    @Test
    void passesTheTrustedHttpIngressTimeRatherThanAClientBodyTimestamp() throws Exception {
        UUID sellerId = UUID.randomUUID();
        long receivedAt = 1792749600123L;
        when(webhookCredentialValidator.validate(any(), any())).thenReturn(true);
        mockMvc.perform(post("/api/chat/webhook/" + sellerId)
                        .requestAttr(RealtimeDiagnostics.RECEIVED_AT_ATTRIBUTE, receivedAt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"event\":\"connection.update\",\"receivedAt\":\"2099-01-01T00:00:00Z\"}"))
                .andExpect(status().isOk());
        verify(messageProcessingService).processIncomingMessage(eq(sellerId), any(), any(),
                eq(Instant.ofEpochMilli(receivedAt)));
    }

    @Test
    void absentIngressAttributeUsesServerTimeAndNotTheClientBodyField() throws Exception {
        UUID sellerId = UUID.randomUUID();
        when(webhookCredentialValidator.validate(any(), any())).thenReturn(true);
        Instant before = Instant.now();
        mockMvc.perform(post("/api/chat/webhook/" + sellerId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"event\":\"connection.update\",\"receivedAt\":\"2099-01-01T00:00:00Z\"}"))
                .andExpect(status().isOk());
        var receivedAt = ArgumentCaptor.forClass(Instant.class);
        verify(messageProcessingService).processIncomingMessage(eq(sellerId), any(), any(), receivedAt.capture());
        assertThat(receivedAt.getValue()).isBetween(before.minusMillis(1), Instant.now());
    }
}
