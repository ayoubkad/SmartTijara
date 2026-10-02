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
    private static final String SEND_MEDIA_PATH = "/message/sendMedia/{instanceName}";
    private static final String GET_MEDIA_PATH = "/chat/getBase64FromMediaMessage/{instanceName}";
    private static final String DELETE_INSTANCE_PATH = "/instance/delete/{instanceName}";
    private static final String RATE_LIMITED_DETAIL = "RATE_LIMITED";

    private final EvolutionApiProperties properties;
    private final MeterRegistry meterRegistry;
    private final StringRedisTemplate redisTemplate;

    private RestClient restClient;
    private RestClient mediaRestClient;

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

        JdkClientHttpRequestFactory mediaRequestFactory = new JdkClientHttpRequestFactory(httpClient);
        mediaRequestFactory.setReadTimeout(properties.mediaReadTimeout());

        this.mediaRestClient = RestClient.builder()
                .baseUrl(properties.baseUrl())
                .defaultHeader("apikey", properties.apiKey())
                .requestFactory(mediaRequestFactory)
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

    public void sendMediaMessage(UUID sellerId, String userId, String mediaUrl, String mediaType, String caption) {
        String mockEnv = System.getenv("MOCK_DELIVERY_MODE");
        if ("true".equalsIgnoreCase(mockEnv) || "active".equalsIgnoreCase(mockEnv)) {
            log.info("[MOCK MODE ACTIVE] Intercepted real-time WhatsApp media dispatch sellerId={} phone={}",
                    sellerId, LogSanitizer.maskPhone(userId));
            return;
        }

        // 1. SSRF Guard: Validate media URL is a safe public HTTPS endpoint
        if (!com.smarttijara.security.UrlSecurityValidator.isSafePublicHttpsUrl(mediaUrl)) {
            log.warn("🚨 [SSRF Guard] Rejected unsafe media URL for sellerId={}, userId={}. Falling back to text message.",
                    sellerId, LogSanitizer.maskPhone(userId));
            sendTextMessage(sellerId, userId, caption);
            return;
        }

        String resolvedMediaType = StringUtils.hasText(mediaType) ? mediaType.trim().toLowerCase(java.util.Locale.ROOT) : "image";
        String mimeType = resolveMimeType(mediaUrl, resolvedMediaType);

        try {
            String instanceName = resolveInstanceName(sellerId);

            JsonNode response = mediaRestClient.post()
                    .uri(SEND_MEDIA_PATH, instanceName)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new SendMediaRequest(userId, resolvedMediaType, mimeType, caption, mediaUrl.trim()))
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
                if (response.has("status") && "error".equalsIgnoreCase(response.get("status").asText())) {
                    String errorMsg = response.has("message") ? response.get("message").asText() : "Evolution API returned 200 OK with internal error status.";
                    throw new EvolutionApiException(HttpStatus.INTERNAL_SERVER_ERROR, errorMsg);
                }
                if (response.has("error")) {
                    String errorMsg = response.get("error").isTextual() ? response.get("error").asText() : response.get("error").toString();
                    throw new EvolutionApiException(HttpStatus.INTERNAL_SERVER_ERROR, errorMsg);
                }
            }
        } catch (Exception mediaEx) {
            log.warn("⚠️ [Media Delivery Failed - Fallback to Text] WhatsApp media dispatch failed for sellerId={}, userId={}: {}. Falling back to sendTextMessage.",
                    sellerId, LogSanitizer.maskPhone(userId), mediaEx.getClass().getSimpleName());
            sendTextMessage(sellerId, userId, caption);
        }
    }

    private static String resolveMimeType(String mediaUrl, String mediaType) {
        if (mediaUrl != null) {
            String lower = mediaUrl.toLowerCase(java.util.Locale.ROOT);
            if (lower.endsWith(".png")) {
                return "image/png";
            }
            if (lower.endsWith(".webp")) {
                return "image/webp";
            }
            if (lower.endsWith(".gif")) {
                return "image/gif";
            }
            if (lower.endsWith(".mp4")) {
                return "video/mp4";
            }
        }
        return "image/jpeg";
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

        return mediaRestClient.post()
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

    /**
     * Asynchronously deletes an Evolution API instance to clean up ghost/orphan instances.
     * Resilience: Ignores 404 (instance already gone) and catches all errors without bubbling exceptions.
     */
    public void deleteInstance(String instanceName) {
        if (!StringUtils.hasText(instanceName)) {
            log.warn("Cannot delete Evolution instance: instanceName is blank");
            return;
        }

        try {
            restClient.delete()
                    .uri(DELETE_INSTANCE_PATH, instanceName.trim())
                    .retrieve()
                    .onStatus(
                            status -> status.value() == HttpStatus.NOT_FOUND.value(),
                            (request, response) -> {
                                log.debug("Evolution instance already deleted or not found: instance={}", instanceName);
                            }
                    )
                    .onStatus(HttpStatusCode::isError, (request, response) -> {
                        throw new EvolutionApiException(
                                response.getStatusCode(),
                                extractDetail(response, "Evolution instance deletion failed.")
                        );
                    })
                    .toBodilessEntity();
            log.info("Successfully deleted Evolution instance: instance={}", instanceName);
        } catch (EvolutionApiException ex) {
            if (ex.status() != null && ex.status().value() == HttpStatus.NOT_FOUND.value()) {
                log.debug("Evolution instance already deleted or not found: instance={}", instanceName);
            } else {
                log.warn("Evolution API returned error while deleting instance: instance={} status={} errorType={}",
                        instanceName, ex.status(), ex.getClass().getSimpleName());
            }
        } catch (Exception ex) {
            log.warn("Failed to delete Evolution instance: instance={} errorType={}", instanceName, ex.getClass().getSimpleName());
        }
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

    private record SendMediaRequest(
            String number,
            @com.fasterxml.jackson.annotation.JsonProperty("mediatype")
            String mediatype,
            String mimetype,
            String caption,
            String media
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
