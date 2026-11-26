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
import java.util.Optional;
import com.smarttijara.auth.PhoneNumberUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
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
    private static final java.util.Map<String, String> EXTENSION_MIME_TYPES = java.util.Map.of(
            ".png", "image/png",
            ".webp", "image/webp",
            ".gif", "image/gif",
            ".mp4", "video/mp4"
    );

    private record PostTarget(String path, String instanceName) {}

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
    // A transport exception can follow provider acceptance. Every caller gets
    // one attempt; durable intent ownership belongs to the dispatching service.
    public boolean sendTextMessage(UUID sellerId, String userId, String text) {
        if (isMockDelivery()) {
            log.info("[MOCK MODE ACTIVE] Intercepted real-time WhatsApp dispatch sellerId={} phone={}",
                    sellerId, LogSanitizer.maskPhone(userId));
            return false;
        }

        String instanceName = resolveInstanceName(sellerId);
        requireProviderAcceptance(sendTextSingleAttempt(instanceName, userId, text));
        return true;
    }

    /**
     * An outbox reservation allows one attempt only: timeout/unknown outcomes cannot be retried safely.
     * Reuses the normal text request and credentials; MOCK mode never means provider acceptance.
     */
    public boolean sendTextMessageOnce(UUID sellerId, String expectedInstanceName, String userId, String text) {
        if (isMockDelivery()) {
            return false;
        }
        String instanceName = resolveInstanceName(sellerId);
        if (!instanceName.equals(expectedInstanceName)) {
            throw new EvolutionApiException(HttpStatus.CONFLICT, "INSTANCE_MAPPING_CHANGED");
        }
        JsonNode response = sendTextSingleAttempt(instanceName, userId, text);
        requireProviderAcceptance(response);
        return true;
    }

    /** Same text transport for a degraded AI reply whose lost acknowledgment must never trigger a retry. */
    public boolean sendTextMessageOnce(UUID sellerId, String userId, String text) {
        if (isMockDelivery()) return false;
        return sendTextMessageOnce(sellerId, resolveInstanceName(sellerId), userId, text);
    }

    /** Read only, instance-scoped owner lookup. Raw provider credentials/metadata are never returned or logged. */
    public Optional<String> getConnectedSenderNumber(UUID sellerId, String expectedInstanceName) {
        if (isMockDelivery()) {
            return Optional.empty();
        }
        String instanceName = resolveInstanceName(sellerId);
        if (!instanceName.equals(expectedInstanceName)) {
            return Optional.empty();
        }
        JsonNode response = restClient.get()
                .uri(uri -> uri.path("/instance/fetchInstances").queryParam("instanceName", instanceName).build())
                .retrieve()
                .body(JsonNode.class);
        if (response == null) {
            return Optional.empty();
        }
        return resolveUniqueConnectedOwner(response, instanceName);
    }

    private static Optional<String> resolveUniqueConnectedOwner(JsonNode response, String instanceName) {
        Iterable<JsonNode> candidates = response.isArray() ? response : java.util.List.of(response);
        String owner = null;
        for (JsonNode candidate : candidates) {
            Optional<String> matched = extractMatchingOpenOwnerJid(candidate, instanceName);
            if (matched.isEmpty()) {
                continue;
            }
            String number = normalizeOwnerJid(matched.get());
            if (isConflictingOrInvalidOwner(owner, number)) {
                return Optional.empty();
            }
            owner = number;
        }
        return Optional.ofNullable(owner);
    }

    private static Optional<String> extractMatchingOpenOwnerJid(JsonNode candidate, String instanceName) {
        JsonNode instance = candidate.has("instance") ? candidate.path("instance") : candidate;
        String name = instance.path("name").asText(instance.path("instanceName").asText(null));
        String state = instance.path("connectionStatus").asText(instance.path("status").asText(null));
        if (!instanceName.equals(name) || !"open".equalsIgnoreCase(state)) {
            return Optional.empty();
        }
        String jid = instance.path("ownerJid").asText(null);
        if (jid == null || !jid.matches("[0-9]{10,15}(:[0-9]+)?@s\\.whatsapp\\.net")) {
            return Optional.empty();
        }
        return Optional.of(jid);
    }

    private static String normalizeOwnerJid(String jid) {
        return PhoneNumberUtils.normalize(jid.substring(0, jid.indexOf('@')).split(":", 2)[0]);
    }

    private static boolean isConflictingOrInvalidOwner(String currentOwner, String candidateNumber) {
        if (!PhoneNumberUtils.isValid(candidateNumber)) {
            return true;
        }
        return currentOwner != null && !currentOwner.equals(candidateNumber);
    }

    public boolean isMockDeliveryMode() {
        return isMockDelivery();
    }

    private static boolean isMockDelivery() {
        String mode = System.getenv("MOCK_DELIVERY_MODE");
        return "true".equalsIgnoreCase(mode) || "active".equalsIgnoreCase(mode);
    }

    private JsonNode sendTextSingleAttempt(String instanceName, String userId, String text) {
        JsonNode response = postEvolutionJson(
                restClient,
                new PostTarget(SEND_TEXT_PATH, instanceName),
                new SendTextRequest(userId, text),
                JsonNode.class);
        assertNoEmbeddedError(response);
        return response;
    }

    public boolean sendMediaMessage(UUID sellerId, String userId, String mediaUrl, String mediaType, String caption) {
        if (isMockDelivery()) {
            log.info("[MOCK MODE ACTIVE] Intercepted real-time WhatsApp media dispatch sellerId={} phone={}",
                    sellerId, LogSanitizer.maskPhone(userId));
            return false;
        }

        // 1. SSRF Guard: Validate media URL is a safe public HTTPS endpoint
        if (!com.smarttijara.security.UrlSecurityValidator.isSafePublicHttpsUrl(mediaUrl)) {
            log.warn("🚨 [SSRF Guard] Rejected unsafe mediaUrl={} for sellerId={}, userId={}. Falling back to text message.",
                    LogSanitizer.sanitize(mediaUrl), sellerId, LogSanitizer.maskPhone(userId));
            return sendTextMessage(sellerId, userId, caption);
        }

        String resolvedMediaType = StringUtils.hasText(mediaType) ? mediaType.trim().toLowerCase(java.util.Locale.ROOT) : "image";
        String mimeType = resolveMimeType(mediaUrl, resolvedMediaType);
        String instanceName = resolveInstanceName(sellerId);

        JsonNode response = postEvolutionJson(
                mediaRestClient,
                new PostTarget(SEND_MEDIA_PATH, instanceName),
                new SendMediaRequest(userId, resolvedMediaType, mimeType, caption, mediaUrl.trim()),
                JsonNode.class);
        assertNoEmbeddedError(response);
        requireProviderAcceptance(response);
        return true;
    }

    private <T> T postEvolutionJson(RestClient client, PostTarget target, Object payload, Class<T> responseType) {
        return client.post()
                .uri(target.path(), target.instanceName())
                .contentType(MediaType.APPLICATION_JSON)
                .body(payload)
                .retrieve()
                .onStatus(status -> status.value() == HttpStatus.BAD_REQUEST.value(), this::handleBadRequest)
                .onStatus(status -> status.value() == HttpStatus.NOT_FOUND.value(), this::handleInstanceNotFound)
                .onStatus(status -> status.value() == HttpStatus.TOO_MANY_REQUESTS.value(), this::handleRateLimited)
                .onStatus(HttpStatusCode::isError, this::handleUnexpectedError)
                .body(responseType);
    }

    private static void assertNoEmbeddedError(JsonNode response) {
        if (response == null) {
            return;
        }
        // Protect against "Fake HTTP 200 OK" where the Evolution API encapsulates an error inside the JSON body
        String errorMessage = extractEmbeddedErrorMessage(response);
        if (errorMessage != null) {
            throw new EvolutionApiException(HttpStatus.INTERNAL_SERVER_ERROR, errorMessage);
        }
    }

    private static String extractEmbeddedErrorMessage(JsonNode response) {
        if (response.has("status") && "error".equalsIgnoreCase(response.get("status").asText())) {
            return response.has("message")
                    ? response.get("message").asText()
                    : "Evolution API returned 200 OK with internal error status.";
        }
        if (response.has("error")) {
            JsonNode errorNode = response.get("error");
            return errorNode.isTextual() ? errorNode.asText() : errorNode.toString();
        }
        return null;
    }

    private static void requireProviderAcceptance(JsonNode response) {
        if (response == null || !StringUtils.hasText(response.path("key").path("id").asText(null))) {
            throw new EvolutionApiException(HttpStatus.BAD_GATEWAY, "PROVIDER_ACCEPTANCE_UNCONFIRMED");
        }
    }

    private static String resolveMimeType(String mediaUrl, String mediaType) {
        if ("video".equals(mediaType)) {
            return "video/mp4";
        }
        if (mediaUrl == null) {
            return "image/jpeg";
        }
        String lower = mediaUrl.toLowerCase(java.util.Locale.ROOT);
        for (java.util.Map.Entry<String, String> entry : EXTENSION_MIME_TYPES.entrySet()) {
            if (lower.endsWith(entry.getKey())) {
                return entry.getValue();
            }
        }
        return "image/jpeg";
    }

    @SuppressWarnings("unused")
    private boolean sendTextCircuitFallback(UUID sellerId, String userId, String text, Throwable cause) {
        meterRegistry.counter("gateway.evolution.circuit_open").increment();
        throw new EvolutionApiException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "WhatsApp delivery is temporarily unavailable."
        );
    }

    public GetMediaResponse getBase64FromMediaMessage(UUID sellerId, JsonNode rawMessage) {
        String instanceName = resolveInstanceName(sellerId);
        return postEvolutionJson(
                mediaRestClient,
                new PostTarget(GET_MEDIA_PATH, instanceName),
                new GetMediaRequest(rawMessage, false),
                GetMediaResponse.class);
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
                log.warn("Evolution API returned error while deleting instance: instance={} status={} error={}",
                        instanceName, ex.status(), ex.getMessage());
            }
        } catch (Exception ex) {
            log.warn("Failed to delete Evolution instance: instance={} error={}", instanceName, ex.getMessage());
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
