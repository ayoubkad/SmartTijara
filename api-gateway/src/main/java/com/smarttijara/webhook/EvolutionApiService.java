package com.smarttijara.webhook;

import com.fasterxml.jackson.databind.JsonNode;
import com.smarttijara.common.LogSanitizer;
import com.smarttijara.config.EvolutionApiProperties;
import com.smarttijara.exception.EvolutionApiException;
import com.smarttijara.exception.EvolutionInstanceNotFoundException;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PostConstruct;
import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.retry.annotation.Backoff;
import org.springframework.retry.annotation.Recover;
import org.springframework.retry.annotation.Retryable;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.data.redis.core.StringRedisTemplate;

@Service
@RequiredArgsConstructor
public class EvolutionApiService {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(EvolutionApiService.class);

    private static final String INSTANCE_KEY_PREFIX = "smarttijara:wa:instance:";
    private static final String SEND_TEXT_PATH = "/message/sendText/{instanceName}";
    private static final String GET_MEDIA_PATH = "/chat/getBase64FromMediaMessage/{instanceName}";
    private static final String RATE_LIMITED_DETAIL = "RATE_LIMITED";

    private final EvolutionApiProperties properties;
    private final MeterRegistry meterRegistry;
    private final StringRedisTemplate redisTemplate;

    private RestClient restClient;

    @PostConstruct
    void initRestClient() {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(properties.connectTimeout())
                .build();

        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(properties.readTimeout());

        this.restClient = RestClient.builder()
                .baseUrl(properties.baseUrl())
                .defaultHeader("apikey", properties.apiKey())
                .requestFactory(requestFactory)
                .build();
    }

    @io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker(
            name = "evolutionApi",
            fallbackMethod = "sendTextCircuitFallback"
    )
    @Retryable(
            value = {EvolutionApiException.class, ResourceAccessException.class},
            maxAttempts = 2,
            backoff = @Backoff(delay = 500)
    )
    public void sendTextMessage(UUID sellerId, String userId, String text) {
        String mockEnv = System.getenv("MOCK_DELIVERY_MODE");
        if ("true".equalsIgnoreCase(mockEnv) || "active".equalsIgnoreCase(mockEnv)) {
            log.info("[MOCK MODE ACTIVE] Intercepted real-time WhatsApp dispatch sellerId={} phone={}",
                    sellerId, LogSanitizer.maskPhone(userId));
            return;
        }

        String instanceName = resolveInstanceName(sellerId);

        JsonNode response = restClient.post()
                .uri(SEND_TEXT_PATH, instanceName)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new SendTextRequest(userId, text))
                .retrieve()
                .onStatus(
                        status -> status.value() == HttpStatus.BAD_REQUEST.value(),
                        this::handleBadRequest
                )
                .onStatus(
                        status -> status.value() == HttpStatus.NOT_FOUND.value(),
                        this::handleInstanceNotFound
                )
                .onStatus(
                        status -> status.value() == HttpStatus.TOO_MANY_REQUESTS.value(),
                        this::handleRateLimited
                )
                .onStatus(HttpStatusCode::isError, this::handleUnexpectedError)
                .body(JsonNode.class);

        if (response != null) {
            // Protect against "Fake HTTP 200 OK" where the Evolution API encapsulates an error inside the JSON body
            if (response.has("status") && "error".equalsIgnoreCase(response.get("status").asText())) {
                String errorMsg = response.has("message") ? response.get("message").asText() : "Evolution API returned 200 OK with internal error status.";
                throw new EvolutionApiException(HttpStatus.INTERNAL_SERVER_ERROR, errorMsg);
            }
            if (response.has("error")) {
                String errorMsg = response.get("error").isTextual() ? response.get("error").asText() : response.get("error").toString();
                throw new EvolutionApiException(HttpStatus.INTERNAL_SERVER_ERROR, errorMsg);
            }
            // Some versions of evolution API return an array with key {"key": {"remoteJid": "...", ...}} on success
            // If it returns {"error": ...}, we catch it above.
        }
    }

    @SuppressWarnings("unused")
    private void sendTextCircuitFallback(UUID sellerId, String userId, String text, Throwable cause) {
        meterRegistry.counter("gateway.evolution.circuit_open").increment();
        throw new EvolutionApiException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "WhatsApp delivery is temporarily unavailable."
        );
    }

    @Recover
    public void recoverSendText(Exception exception, UUID sellerId, String userId, String text) {
        meterRegistry.counter("gateway.evolution.send_failed").increment();
        if (exception instanceof EvolutionApiException evolutionException) {
            log.error(
                    "Final failure sending WhatsApp message via Evolution sellerId={} userId={} status={} errorType={}",
                    sellerId,
                    LogSanitizer.maskPhone(userId),
                    evolutionException.status(),
                    exception.getClass().getSimpleName()
            );
        } else {
            log.error(
                    "Final failure sending WhatsApp message via Evolution due to connection/system issue sellerId={} userId={} errorType={}",
                    sellerId,
                    LogSanitizer.maskPhone(userId),
                    exception.getClass().getSimpleName()
            );
        }
        throw new EvolutionApiException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "Le service WhatsApp est temporairement indisponible. Veuillez réessayer plus tard."
        );
    }

    public GetMediaResponse getBase64FromMediaMessage(UUID sellerId, JsonNode rawMessage) {
        String instanceName = resolveInstanceName(sellerId);

        return restClient.post()
                .uri(GET_MEDIA_PATH, instanceName)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new GetMediaRequest(rawMessage, false))
                .retrieve()
                .onStatus(
                        status -> status.value() == HttpStatus.BAD_REQUEST.value(),
                        this::handleBadRequest
                )
                .onStatus(
                        status -> status.value() == HttpStatus.NOT_FOUND.value(),
                        this::handleInstanceNotFound
                )
                .onStatus(
                        status -> status.value() == HttpStatus.TOO_MANY_REQUESTS.value(),
                        this::handleRateLimited
                )
                .onStatus(HttpStatusCode::isError, this::handleUnexpectedError)
                .body(GetMediaResponse.class);
    }

    private String resolveInstanceName(UUID sellerId) {
        String instanceName = redisTemplate.opsForValue().get(INSTANCE_KEY_PREFIX + sellerId);
        if (!StringUtils.hasText(instanceName)) {
            throw new EvolutionInstanceNotFoundException(sellerId);
        }
        return instanceName;
    }

    private void handleBadRequest(HttpRequest request, ClientHttpResponse response) throws IOException {
        throw new EvolutionApiException(
                HttpStatus.BAD_REQUEST,
                extractDetail(response, "INVALID_NUMBER")
        );
    }

    private void handleInstanceNotFound(HttpRequest request, ClientHttpResponse response) throws IOException {
        throw new EvolutionApiException(
                HttpStatus.NOT_FOUND,
                extractDetail(response, "INSTANCE_NOT_FOUND")
        );
    }

    private void handleRateLimited(HttpRequest request, ClientHttpResponse response) {
        throw new EvolutionApiException(HttpStatus.TOO_MANY_REQUESTS, RATE_LIMITED_DETAIL);
    }

    private void handleUnexpectedError(HttpRequest request, ClientHttpResponse response) throws IOException {
        throw new EvolutionApiException(
                response.getStatusCode(),
                extractDetail(response, "Evolution API request failed.")
        );
    }

    private String extractDetail(ClientHttpResponse response, String fallback) throws IOException {
        byte[] body = response.getBody().readAllBytes();
        if (body == null || body.length == 0) {
            return fallback;
        }

        String detail = new String(body, StandardCharsets.UTF_8).trim();
        return StringUtils.hasText(detail) ? detail : fallback;
    }

    private record SendTextRequest(
            String number,
            String text
    ) {
    }

    private record GetMediaRequest(
            @com.fasterxml.jackson.annotation.JsonProperty("message")
            JsonNode message,
            @com.fasterxml.jackson.annotation.JsonProperty("convertToMp4")
            boolean convertToMp4
    ) {}

    @com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
    public record GetMediaResponse(
            @com.fasterxml.jackson.annotation.JsonProperty("base64")
            String base64,
            String mimetype
    ) {
    }
}
