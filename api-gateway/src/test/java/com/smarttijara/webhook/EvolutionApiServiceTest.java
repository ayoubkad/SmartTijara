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

        // Overwrite the restClient that was constructed in @PostConstruct
        ReflectionTestUtils.setField(evolutionApiService, "restClient", restClient);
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
                .thenReturn(null);

        UUID sellerId = UUID.randomUUID();
        String phone = "212600000000";
        String text = "Test message";

        evolutionApiService.sendTextMessage(sellerId, phone, text);

        verify(restClient, times(2)).post();
        verify(failureCounter, never()).increment();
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
