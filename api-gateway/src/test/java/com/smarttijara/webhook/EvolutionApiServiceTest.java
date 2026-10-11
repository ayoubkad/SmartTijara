package com.smarttijara.webhook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.smarttijara.config.EvolutionApiProperties;
import com.smarttijara.exception.EvolutionApiException;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.retry.annotation.EnableRetry;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

@ExtendWith(SpringExtension.class)
class EvolutionApiServiceTest {

    @Configuration
    @EnableRetry
    @Import(EvolutionApiService.class)
    static class TestConfig {
        @Bean
        public EvolutionApiProperties evolutionApiProperties() {
            return new EvolutionApiProperties(
                    "http://localhost:8080",
                    "test-api-key",
                    "test-webhook-secret",
                    java.time.Duration.ofSeconds(1),
                    java.time.Duration.ofSeconds(1),
                    java.time.Duration.ofSeconds(1)
            );
        }

        @Bean
        public RestClient restClient() {
            return mock(RestClient.class);
        }

        @Bean
        public StringRedisTemplate stringRedisTemplate() {
            return mock(StringRedisTemplate.class);
        }

        @Bean
        public MeterRegistry meterRegistry() {
            MeterRegistry registry = mock(MeterRegistry.class);
            Counter counter = mock(Counter.class);
            when(registry.counter(anyString())).thenReturn(counter);
            return registry;
        }
    }

    @Autowired
    private EvolutionApiService evolutionApiService;

    @Autowired
    private RestClient restClient;

    @Autowired
    private StringRedisTemplate stringRedisTemplate;

    @Autowired
    private MeterRegistry meterRegistry;

    private Counter failureCounter;
    private ValueOperations<String, String> valueOperations;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        reset(restClient, stringRedisTemplate, meterRegistry);
        failureCounter = mock(Counter.class);
        when(meterRegistry.counter("gateway.evolution.send_failed")).thenReturn(failureCounter);

        valueOperations = mock(ValueOperations.class);
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get(anyString())).thenReturn("test-instance");

        // Overwrite the restClient and mediaRestClient that were constructed in @PostConstruct
        ReflectionTestUtils.setField(evolutionApiService, "restClient", restClient);
        ReflectionTestUtils.setField(evolutionApiService, "mediaRestClient", restClient);
    }

    @Test
    void sendTextMessageRetriesAndRecoversOnResourceAccessException() {
        mockRestClientFailure(new ResourceAccessException("Connection timed out"));

        UUID sellerId = UUID.randomUUID();
        String phone = "212600000000";
        String text = "Test message";

        assertThatThrownBy(() -> evolutionApiService.sendTextMessage(sellerId, phone, text))
                .isInstanceOf(EvolutionApiException.class)
                .hasMessage("Le service WhatsApp est temporairement indisponible. Veuillez réessayer plus tard.");

        // verify post was called twice due to maxAttempts = 2
        verify(restClient, times(2)).post();
        // verify failure counter was incremented in @Recover
        verify(failureCounter, times(1)).increment();
    }

    @Test void degradedSingleAttemptTextDoesNotRunSpringRetryAfterAmbiguousTimeout() {
        mockRestClientFailure(new ResourceAccessException("Synthetic lost acknowledgment"));
        assertThatThrownBy(() -> evolutionApiService.sendTextMessageOnce(UUID.randomUUID(), "212600000000", "Safe fallback"))
                .isInstanceOf(ResourceAccessException.class);
        verify(restClient, times(1)).post();
        verify(failureCounter, never()).increment();
    }

    @Test void degradedSingleAttemptTextDoesNotRunSpringRetryAfterProviderError() {
        mockRestClientFailure(new EvolutionApiException(HttpStatus.INTERNAL_SERVER_ERROR, "Synthetic provider error"));
        assertThatThrownBy(() -> evolutionApiService.sendTextMessageOnce(UUID.randomUUID(), "212600000000", "Safe fallback"))
                .isInstanceOf(EvolutionApiException.class);
        verify(restClient, times(1)).post();
        verify(failureCounter, never()).increment();
    }

    @Test
    void sendTextMessageRetriesAndRecoversOnEvolutionApiException() {
        mockRestClientFailure(new EvolutionApiException(HttpStatus.INTERNAL_SERVER_ERROR, "External server error"));

        UUID sellerId = UUID.randomUUID();
        String phone = "212600000000";
        String text = "Test message";

        assertThatThrownBy(() -> evolutionApiService.sendTextMessage(sellerId, phone, text))
                .isInstanceOf(EvolutionApiException.class)
                .hasMessage("Le service WhatsApp est temporairement indisponible. Veuillez réessayer plus tard.");

        // verify post was called twice due to maxAttempts = 2
        verify(restClient, times(2)).post();
        // verify failure counter was incremented in @Recover
        verify(failureCounter, times(1)).increment();
    }

    @Test
    @SuppressWarnings("unchecked")
    void sendTextMessageSucceedsOnSecondAttempt() {
        // First call fails, second succeeds
        RestClient.RequestBodyUriSpec postSpec = mock(RestClient.RequestBodyUriSpec.class);
        RestClient.RequestBodySpec bodySpec = mock(RestClient.RequestBodySpec.class);
        RestClient.ResponseSpec responseSpec = mock(RestClient.ResponseSpec.class);

        when(restClient.post()).thenReturn(postSpec);
        when(postSpec.uri(anyString(), anyString())).thenReturn(bodySpec);
        when(bodySpec.contentType(any(MediaType.class))).thenReturn(bodySpec);
        
        // Stub all overloads of body
        when(bodySpec.body(any(Object.class))).thenReturn(bodySpec);
        when(bodySpec.body(any(), any(ParameterizedTypeReference.class))).thenReturn(bodySpec);
        
        when(bodySpec.retrieve()).thenReturn(responseSpec);
        when(responseSpec.onStatus(any(), any())).thenReturn(responseSpec);
        
        // Throws exception first, then returns bodiless entity
        when(responseSpec.body(JsonNode.class))
                .thenThrow(new ResourceAccessException("Timeout"))
                .thenReturn(new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode().set("key", new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode().put("id", "synthetic-accepted")));

        UUID sellerId = UUID.randomUUID();
        String phone = "212600000000";
        String text = "Test message";

        evolutionApiService.sendTextMessage(sellerId, phone, text);

        verify(restClient, times(2)).post();
        verify(failureCounter, never()).increment();
    }

    @Test
    @SuppressWarnings("unchecked")
    void sendMediaMessageSucceedsWithSafeUrl() {
        RestClient.RequestBodyUriSpec postSpec = mock(RestClient.RequestBodyUriSpec.class);
        RestClient.RequestBodySpec bodySpec = mock(RestClient.RequestBodySpec.class);
        RestClient.ResponseSpec responseSpec = mock(RestClient.ResponseSpec.class);

        when(restClient.post()).thenReturn(postSpec);
        when(postSpec.uri(eq("/message/sendMedia/{instanceName}"), anyString())).thenReturn(bodySpec);
        when(bodySpec.contentType(any(MediaType.class))).thenReturn(bodySpec);
        when(bodySpec.body(any(Object.class))).thenReturn(bodySpec);
        when(bodySpec.retrieve()).thenReturn(responseSpec);
        when(responseSpec.onStatus(any(), any())).thenReturn(responseSpec);
        when(responseSpec.body(JsonNode.class)).thenReturn(new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode().set("key", new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode().put("id", "synthetic-accepted")));

        UUID sellerId = UUID.randomUUID();
        String phone = "212600000000";
        // Synthetic public IP avoids external DNS; HTTP remains mocked.
        String mediaUrl = "https://8.8.8.8/photo-123.jpg";
        String caption = "Here is your product photo";

        evolutionApiService.sendMediaMessage(sellerId, phone, mediaUrl, "image", caption);

        verify(restClient, times(1)).post();
        verify(postSpec).uri("/message/sendMedia/{instanceName}", "test-instance");
    }

    @Test
    @SuppressWarnings("unchecked")
    void sendMediaMessageWithUnsafeUrlFallsBackToTextMessage() {
        RestClient.RequestBodyUriSpec postSpec = mock(RestClient.RequestBodyUriSpec.class);
        RestClient.RequestBodySpec bodySpec = mock(RestClient.RequestBodySpec.class);
        RestClient.ResponseSpec responseSpec = mock(RestClient.ResponseSpec.class);

        when(restClient.post()).thenReturn(postSpec);
        when(postSpec.uri(eq("/message/sendText/{instanceName}"), anyString())).thenReturn(bodySpec);
        when(bodySpec.contentType(any(MediaType.class))).thenReturn(bodySpec);
        when(bodySpec.body(any(Object.class))).thenReturn(bodySpec);
        when(bodySpec.retrieve()).thenReturn(responseSpec);
        when(responseSpec.onStatus(any(), any())).thenReturn(responseSpec);
        when(responseSpec.body(JsonNode.class)).thenReturn(new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode().set("key", new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode().put("id", "synthetic-accepted")));

        UUID sellerId = UUID.randomUUID();
        String phone = "212600000000";
        String unsafeUrl = "http://localhost:8080/secret.jpg";
        String caption = "Here is your product photo";

        evolutionApiService.sendMediaMessage(sellerId, phone, unsafeUrl, "image", caption);

        // Dispatches text message instead
        verify(postSpec).uri("/message/sendText/{instanceName}", "test-instance");
    }

    @Test
    @SuppressWarnings("unchecked")
    void sendMediaMessageWhenMediaFailsFallsBackToTextMessage() {
        RestClient.RequestBodyUriSpec postSpecMedia = mock(RestClient.RequestBodyUriSpec.class);
        RestClient.RequestBodySpec bodySpecMedia = mock(RestClient.RequestBodySpec.class);
        RestClient.ResponseSpec responseSpecMedia = mock(RestClient.ResponseSpec.class);

        RestClient.RequestBodyUriSpec postSpecText = mock(RestClient.RequestBodyUriSpec.class);
        RestClient.RequestBodySpec bodySpecText = mock(RestClient.RequestBodySpec.class);
        RestClient.ResponseSpec responseSpecText = mock(RestClient.ResponseSpec.class);

        when(restClient.post()).thenReturn(postSpecMedia, postSpecText);
        when(postSpecMedia.uri(eq("/message/sendMedia/{instanceName}"), anyString())).thenReturn(bodySpecMedia);
        when(bodySpecMedia.contentType(any(MediaType.class))).thenReturn(bodySpecMedia);
        when(bodySpecMedia.body(any(Object.class))).thenReturn(bodySpecMedia);
        when(bodySpecMedia.retrieve()).thenReturn(responseSpecMedia);
        when(responseSpecMedia.onStatus(any(), any())).thenReturn(responseSpecMedia);
        when(responseSpecMedia.body(JsonNode.class)).thenThrow(new EvolutionApiException(HttpStatus.BAD_REQUEST, "Media download error"));

        when(postSpecText.uri(eq("/message/sendText/{instanceName}"), anyString())).thenReturn(bodySpecText);
        when(bodySpecText.contentType(any(MediaType.class))).thenReturn(bodySpecText);
        when(bodySpecText.body(any(Object.class))).thenReturn(bodySpecText);
        when(bodySpecText.retrieve()).thenReturn(responseSpecText);
        when(responseSpecText.onStatus(any(), any())).thenReturn(responseSpecText);
        when(responseSpecText.body(JsonNode.class)).thenReturn(new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode().set("key", new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode().put("id", "synthetic-accepted")));

        UUID sellerId = UUID.randomUUID();
        String phone = "212600000000";
        String mediaUrl = "https://8.8.8.8/photo-broken.jpg";
        String caption = "Fallback caption";

        evolutionApiService.sendMediaMessage(sellerId, phone, mediaUrl, "image", caption);

        verify(postSpecMedia).uri("/message/sendMedia/{instanceName}", "test-instance");
        verify(postSpecText).uri("/message/sendText/{instanceName}", "test-instance");
    }

    @Test
    @SuppressWarnings("unchecked")
    void deleteInstanceSendsDeleteRequestWithInstanceName() {
        RestClient.RequestHeadersUriSpec deleteSpec = mock(RestClient.RequestHeadersUriSpec.class);
        RestClient.ResponseSpec responseSpec = mock(RestClient.ResponseSpec.class);

        when(restClient.delete()).thenReturn(deleteSpec);
        when(deleteSpec.uri(eq("/instance/delete/{instanceName}"), eq("smarttijara-test-seller"))).thenReturn(deleteSpec);
        when(deleteSpec.retrieve()).thenReturn(responseSpec);
        when(responseSpec.onStatus(any(), any())).thenReturn(responseSpec);
        when(responseSpec.toBodilessEntity()).thenReturn(org.springframework.http.ResponseEntity.ok().build());

        evolutionApiService.deleteInstance("smarttijara-test-seller");

        verify(restClient).delete();
        verify(deleteSpec).uri("/instance/delete/{instanceName}", "smarttijara-test-seller");
    }

    @Test
    @SuppressWarnings("unchecked")
    void deleteInstanceHandles404GracefullyWithoutThrowing() {
        RestClient.RequestHeadersUriSpec deleteSpec = mock(RestClient.RequestHeadersUriSpec.class);
        RestClient.ResponseSpec responseSpec = mock(RestClient.ResponseSpec.class);

        when(restClient.delete()).thenReturn(deleteSpec);
        when(deleteSpec.uri(eq("/instance/delete/{instanceName}"), anyString())).thenReturn(deleteSpec);
        when(deleteSpec.retrieve()).thenReturn(responseSpec);
        when(responseSpec.onStatus(any(), any())).thenReturn(responseSpec);
        when(responseSpec.toBodilessEntity()).thenThrow(new EvolutionApiException(HttpStatus.NOT_FOUND, "Instance not found"));

        org.junit.jupiter.api.Assertions.assertDoesNotThrow(() ->
                evolutionApiService.deleteInstance("smarttijara-ghost-instance")
        );
    }

    @Test
    @SuppressWarnings("unchecked")
    void deleteInstanceHandles500ErrorGracefullyWithoutThrowing() {
        RestClient.RequestHeadersUriSpec deleteSpec = mock(RestClient.RequestHeadersUriSpec.class);
        RestClient.ResponseSpec responseSpec = mock(RestClient.ResponseSpec.class);

        when(restClient.delete()).thenReturn(deleteSpec);
        when(deleteSpec.uri(eq("/instance/delete/{instanceName}"), anyString())).thenReturn(deleteSpec);
        when(deleteSpec.retrieve()).thenReturn(responseSpec);
        when(responseSpec.onStatus(any(), any())).thenReturn(responseSpec);
        when(responseSpec.toBodilessEntity()).thenThrow(new EvolutionApiException(HttpStatus.INTERNAL_SERVER_ERROR, "Server Error"));

        org.junit.jupiter.api.Assertions.assertDoesNotThrow(() ->
                evolutionApiService.deleteInstance("smarttijara-ghost-instance")
        );
    }

    @Test
    @SuppressWarnings("unchecked")
    void deleteInstanceHandlesResourceAccessExceptionGracefully() {
        RestClient.RequestHeadersUriSpec deleteSpec = mock(RestClient.RequestHeadersUriSpec.class);
        RestClient.ResponseSpec responseSpec = mock(RestClient.ResponseSpec.class);

        when(restClient.delete()).thenReturn(deleteSpec);
        when(deleteSpec.uri(eq("/instance/delete/{instanceName}"), anyString())).thenReturn(deleteSpec);
        when(deleteSpec.retrieve()).thenReturn(responseSpec);
        when(responseSpec.onStatus(any(), any())).thenReturn(responseSpec);
        when(responseSpec.toBodilessEntity()).thenThrow(new ResourceAccessException("Connection timed out"));

        org.junit.jupiter.api.Assertions.assertDoesNotThrow(() ->
                evolutionApiService.deleteInstance("smarttijara-ghost-instance")
        );
    }

    @Test
    void deleteInstanceWithBlankNameDoesNotCallRestClient() {
        evolutionApiService.deleteInstance("");
        evolutionApiService.deleteInstance(null);
        evolutionApiService.deleteInstance("   ");

        verify(restClient, never()).delete();
    }

    @Test
    void notificationAttemptDoesNotRetryAmbiguousTimeout() {
        mockRestClientFailure(new ResourceAccessException("Synthetic timeout"));
        assertThatThrownBy(() -> evolutionApiService.sendTextMessageOnce(UUID.randomUUID(),
                "test-instance", "212600000001", "Synthetic notification"))
                .isInstanceOf(ResourceAccessException.class);
        verify(restClient, times(1)).post();
    }

    @Test
    void notificationAttemptRequiresProviderMessageIdentifier() throws Exception {
        mockTextResponse(new com.fasterxml.jackson.databind.ObjectMapper().readTree("{\"key\":{\"id\":\"synthetic-provider-id\"}}"));
        assertThat(evolutionApiService.sendTextMessageOnce(UUID.randomUUID(), "test-instance",
                "212600000001", "Synthetic notification")).isTrue();
        verify(restClient, times(1)).post();
    }

    @Test
    void normalTextDispatchReturnsTrueOnlyForProviderAcceptance() throws Exception {
        mockTextResponse(new com.fasterxml.jackson.databind.ObjectMapper().readTree("{\"key\":{\"id\":\"synthetic-accepted\"}}"));
        assertThat(evolutionApiService.sendTextMessage(UUID.randomUUID(), "212600000001", "Reply")).isTrue();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"null", "{}", "{\"status\":\"error\"}", "{\"error\":\"synthetic failure\"}"})
    void normalTextDispatchRejectsUnconfirmedHttp200(String json) throws Exception {
        mockTextResponse("null".equals(json) ? null : new com.fasterxml.jackson.databind.ObjectMapper().readTree(json));
        assertThatThrownBy(() -> evolutionApiService.sendTextMessage(UUID.randomUUID(), "212600000001", "Reply"))
                .isInstanceOf(EvolutionApiException.class);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"null", "{}", "{\"status\":\"error\"}", "{\"error\":\"synthetic failure\"}"})
    void notificationAttemptRejectsUnconfirmedOrErrorHttp200(String json) throws Exception {
        mockTextResponse("null".equals(json) ? null : new com.fasterxml.jackson.databind.ObjectMapper().readTree(json));
        assertThatThrownBy(() -> evolutionApiService.sendTextMessageOnce(UUID.randomUUID(),
                "test-instance", "212600000001", "Synthetic notification"))
                .isInstanceOf(EvolutionApiException.class);
        verify(restClient, times(1)).post();
    }

    @Test
    void notificationRejectsChangedInstanceBeforeProviderSend() {
        assertThatThrownBy(() -> evolutionApiService.sendTextMessageOnce(UUID.randomUUID(),
                "foreign-instance", "212600000001", "Synthetic notification"))
                .isInstanceOf(EvolutionApiException.class);
        verify(restClient, never()).post();
    }

    @Test
    void ownerLookupAcceptsOnlyConnectedExpectedInstancePhoneJid() throws Exception {
        mockOwnerResponse("[{\"name\":\"foreign-instance\",\"connectionStatus\":\"open\",\"ownerJid\":\"212600000003@s.whatsapp.net\"},"
                + "{\"name\":\"test-instance\",\"connectionStatus\":\"open\",\"ownerJid\":\"212600000002:4@s.whatsapp.net\"}]");
        assertThat(evolutionApiService.getConnectedSenderNumber(UUID.randomUUID(), "test-instance"))
                .contains("212600000002");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "[]", "{}",
            "[{\"name\":\"foreign-instance\",\"connectionStatus\":\"open\",\"ownerJid\":\"212600000002@s.whatsapp.net\"}]",
            "[{\"name\":\"test-instance\",\"connectionStatus\":\"close\",\"ownerJid\":\"212600000002@s.whatsapp.net\"}]",
            "[{\"name\":\"test-instance\",\"connectionStatus\":\"open\",\"ownerJid\":\"17841400000123456@lid\"}]"
    })
    void ownerLookupNeverFabricatesMissingUnknownOrDisconnectedNumber(String json) throws Exception {
        mockOwnerResponse(json);
        assertThat(evolutionApiService.getConnectedSenderNumber(UUID.randomUUID(), "test-instance")).isEmpty();
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private void mockOwnerResponse(String json) throws Exception {
        RestClient.RequestHeadersUriSpec getSpec = mock(RestClient.RequestHeadersUriSpec.class);
        RestClient.ResponseSpec response = mock(RestClient.ResponseSpec.class);
        when(restClient.get()).thenReturn(getSpec);
        when(getSpec.uri(any(java.util.function.Function.class))).thenReturn(getSpec);
        when(getSpec.retrieve()).thenReturn(response);
        when(response.body(JsonNode.class)).thenReturn(new com.fasterxml.jackson.databind.ObjectMapper().readTree(json));
    }

    private void mockTextResponse(JsonNode json) {
        RestClient.RequestBodyUriSpec postSpec = mock(RestClient.RequestBodyUriSpec.class);
        RestClient.RequestBodySpec body = mock(RestClient.RequestBodySpec.class);
        RestClient.ResponseSpec response = mock(RestClient.ResponseSpec.class);
        when(restClient.post()).thenReturn(postSpec);
        when(postSpec.uri(anyString(), anyString())).thenReturn(body);
        when(body.contentType(any(MediaType.class))).thenReturn(body);
        when(body.body(any(Object.class))).thenReturn(body);
        when(body.retrieve()).thenReturn(response);
        when(response.onStatus(any(), any())).thenReturn(response);
        when(response.body(JsonNode.class)).thenReturn(json);
    }

    @SuppressWarnings("unchecked")
    private void mockRestClientFailure(Exception exception) {
        RestClient.RequestBodyUriSpec postSpec = mock(RestClient.RequestBodyUriSpec.class);
        RestClient.RequestBodySpec bodySpec = mock(RestClient.RequestBodySpec.class);
        RestClient.ResponseSpec responseSpec = mock(RestClient.ResponseSpec.class);

        when(restClient.post()).thenReturn(postSpec);
        when(postSpec.uri(anyString(), anyString())).thenReturn(bodySpec);
        when(bodySpec.contentType(any(MediaType.class))).thenReturn(bodySpec);
        
        // Stub all overloads of body
        when(bodySpec.body(any(Object.class))).thenReturn(bodySpec);
        when(bodySpec.body(any(), any(ParameterizedTypeReference.class))).thenReturn(bodySpec);
        
        when(bodySpec.retrieve()).thenReturn(responseSpec);
        when(responseSpec.onStatus(any(), any())).thenReturn(responseSpec);
        when(responseSpec.body(JsonNode.class)).thenThrow(exception);
    }
}
