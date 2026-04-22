package com.smarttijara.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.config.EvolutionApiProperties;
import com.smarttijara.event.OrphanedInstanceEvent;
import com.smarttijara.exception.EvolutionApiException;
import jakarta.annotation.PostConstruct;
import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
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
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

@Slf4j
@Service
@RequiredArgsConstructor
public class EvolutionOnboardingClient {

    private static final String CREATE_INSTANCE_PATH = "/instance/create";
    private static final String DELETE_INSTANCE_PATH = "/instance/delete/{instanceName}";
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(15);

    private final EvolutionApiProperties properties;
    private final ObjectMapper objectMapper;
    private final ApplicationEventPublisher eventPublisher;

    private RestClient restClient;

    @PostConstruct
    void initRestClient() {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(REQUEST_TIMEOUT)
                .version(HttpClient.Version.HTTP_1_1)
                .build();

        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(REQUEST_TIMEOUT);

        this.restClient = RestClient.builder()
                .baseUrl(properties.baseUrl())
                .defaultHeader("apikey", properties.apiKey())
                .requestFactory(requestFactory)
                .build();
    }

    public String createInstanceAndGetQr(String instanceName) {
        Assert.hasText(instanceName, "Instance name must not be blank");

        JsonNode responseBody = restClient.post()
                .uri(CREATE_INSTANCE_PATH)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new CreateInstanceRequest(instanceName, true, "WHATSAPP-BAILEYS"))
                .retrieve()
                .onStatus(HttpStatusCode::isError, this::handleCreateError)
                .body(JsonNode.class);

        return extractQrCode(responseBody);
    }

    @Retryable(
            retryFor = {EvolutionApiException.class, ResourceAccessException.class},
            maxAttempts = 3,
            backoff = @Backoff(delay = 2000, multiplier = 2.0)
    )
    public void deleteInstance(String instanceName) {
        Assert.hasText(instanceName, "Instance name must not be blank");

        restClient.delete()
                .uri(DELETE_INSTANCE_PATH, instanceName)
                .retrieve()
                .onStatus(
                        status -> status.isError() && status.value() != HttpStatus.NOT_FOUND.value(),
                        this::handleDeleteError
                )
                .toBodilessEntity();
    }

    @Recover
    public void recoverDeleteInstance(Exception ex, String instanceName) {
        log.error(
                "CRITICAL: ORPHANED_WHATSAPP_INSTANCE — manual cleanup required. instance={} error={}",
                instanceName,
                ex.getMessage()
        );
        eventPublisher.publishEvent(new OrphanedInstanceEvent(instanceName));
        // Do NOT rethrow — compensation is best-effort.
    }

    private void handleCreateError(HttpRequest request, ClientHttpResponse response) throws IOException {
        throw new EvolutionApiException(response.getStatusCode(), extractErrorDetail(response, "Failed to create WhatsApp instance."));
    }

    private void handleDeleteError(HttpRequest request, ClientHttpResponse response) throws IOException {
        throw new EvolutionApiException(response.getStatusCode(), extractErrorDetail(response, "Failed to delete WhatsApp instance."));
    }

    private String extractQrCode(JsonNode responseBody) {
        String qrCodeBase64 = extractText(responseBody, "/qrcode/base64");
        if (!StringUtils.hasText(qrCodeBase64)) {
            qrCodeBase64 = extractText(responseBody, "/qrcode");
        }
        if (!StringUtils.hasText(qrCodeBase64)) {
            qrCodeBase64 = extractText(responseBody, "/base64");
        }

        if (!StringUtils.hasText(qrCodeBase64)) {
            throw new EvolutionApiException(HttpStatus.BAD_GATEWAY, "Evolution API did not return a QR code.");
        }

        return qrCodeBase64;
    }

    private String extractText(JsonNode responseBody, String pointer) {
        if (responseBody == null || responseBody.isNull()) {
            return null;
        }

        JsonNode node = responseBody.at(pointer);
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }

        String value = node.asText(null);
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    private String extractErrorDetail(ClientHttpResponse response, String fallback) throws IOException {
        byte[] body = response.getBody().readAllBytes();
        if (body == null || body.length == 0) {
            return fallback;
        }

        JsonNode json = tryParse(body);
        if (json != null) {
            String detail = extractText(json, "/response/message");
            if (!StringUtils.hasText(detail)) {
                detail = extractText(json, "/message");
            }
            if (!StringUtils.hasText(detail)) {
                detail = extractText(json, "/error");
            }
            if (!StringUtils.hasText(detail)) {
                detail = extractText(json, "/detail");
            }
            if (StringUtils.hasText(detail)) {
                return detail;
            }
        }

        String raw = new String(body, StandardCharsets.UTF_8).trim();
        return StringUtils.hasText(raw) ? raw : fallback;
    }

    private JsonNode tryParse(byte[] body) {
        try {
            return objectMapper.readTree(body);
        } catch (IOException exception) {
            log.debug("Unable to parse Evolution API error body as JSON.", exception);
            return null;
        }
    }

    private record CreateInstanceRequest(
            String instanceName,
            boolean qrcode,
            String integration
    ) {
    }
}
