package com.smarttijara.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.WriterException;
import com.google.zxing.client.j2se.MatrixToImageWriter;
import com.google.zxing.qrcode.QRCodeWriter;
import com.smarttijara.config.EvolutionApiProperties;
import com.smarttijara.event.OrphanedInstanceEvent;
import com.smarttijara.exception.EvolutionApiException;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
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
    private static final String CONNECT_INSTANCE_PATH = "/instance/connect/{instanceName}";
    private static final String DELETE_INSTANCE_PATH = "/instance/delete/{instanceName}";
    private static final int QR_FETCH_MAX_ATTEMPTS = 3;
    private static final Duration QR_FETCH_RETRY_DELAY = Duration.ofSeconds(5);
    private static final int QR_IMAGE_SIZE = 320;
    private static final Duration DELETE_GRACE_PERIOD = Duration.ofSeconds(7);
    private static final int DELETE_MAX_ATTEMPTS = 3;
    private static final Duration DELETE_INITIAL_RETRY_DELAY = Duration.ofSeconds(2);
    private static final double DELETE_RETRY_MULTIPLIER = 2.0;
    private static final String SAFE_UPSTREAM_FAILURE_MESSAGE =
            "WhatsApp connection service is temporarily unavailable. Please try again.";
    private static final AtomicInteger DELETE_THREAD_COUNTER = new AtomicInteger();

    private final EvolutionApiProperties properties;
    private final ObjectMapper objectMapper;
    private final ApplicationEventPublisher eventPublisher;
    private final ScheduledExecutorService deleteScheduler = Executors.newScheduledThreadPool(2, deleteThreadFactory());

    private RestClient restClient;

    @PostConstruct
    void initRestClient() {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(properties.connectTimeout())
                .version(HttpClient.Version.HTTP_1_1)
                .build();

        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(properties.readTimeout());

        this.restClient = RestClient.builder()
                .baseUrl(properties.baseUrl())
                .defaultHeader("apikey", properties.apiKey())
                .requestFactory(requestFactory)
                .build();
    }

    @PreDestroy
    void shutdownDeleteScheduler() {
        deleteScheduler.shutdown();
    }

    public String createInstanceAndGetQr(String instanceName) {
        String qrCode = createInstance(instanceName);
        if (StringUtils.hasText(qrCode)) {
            return qrCode;
        }

        return fetchQrCodeWithRetry(instanceName);
    }

    /**
     * A timed-out create request is safe to retry: Evolution either did not create the
     * instance, or the retry receives its 409 response, which the provisioning service
     * resolves by fetching the existing instance's QR code.
     */
    @Retryable(
            retryFor = {ResourceAccessException.class, RetryableEvolutionApiException.class},
            maxAttempts = 3,
            backoff = @Backoff(delay = 500, multiplier = 2.0, maxDelay = 2_000)
    )
    public String createInstance(String instanceName) {
        Assert.hasText(instanceName, "Instance name must not be blank");

        JsonNode createResponse = restClient.post()
                .uri(CREATE_INSTANCE_PATH)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new CreateInstanceRequest(instanceName, true, "WHATSAPP-BAILEYS"))
                .retrieve()
                .onStatus(HttpStatusCode::isError, this::handleCreateError)
                .body(JsonNode.class);

        return extractQrCodeBase64(createResponse);
    }

    @Recover
    public String recoverCreateInstance(EvolutionApiException ex, String instanceName) {
        if (ex.status() != null) {
            int statusValue = ex.status().value();
            if (statusValue == HttpStatus.CONFLICT.value() || statusValue == HttpStatus.FORBIDDEN.value()) {
                log.info("Evolution instance creation returned status {} (existing instance convergence). Re-throwing for fallback. instance={}",
                        statusValue, instanceName);
                throw ex;
            }
        }
        log.error(
                "Failed to create Evolution instance after retries. instance={} status={} error={}",
                instanceName,
                ex.status(),
                ex.getMessage()
        );
        throw new EvolutionApiException(HttpStatus.BAD_GATEWAY, SAFE_UPSTREAM_FAILURE_MESSAGE);
    }

    @Recover
    public String recoverCreateInstance(ResourceAccessException ex, String instanceName) {
        log.error(
                "Failed to create Evolution instance due to network/timeout error after retries. instance={} error={}",
                instanceName,
                ex.getMessage()
        );
        throw new EvolutionApiException(HttpStatus.BAD_GATEWAY, SAFE_UPSTREAM_FAILURE_MESSAGE);
    }

    @Recover
    public String recoverCreateInstance(Exception ex, String instanceName) {
        log.error(
                "Failed to create Evolution instance due to unexpected error after retries. instance={} error={}",
                instanceName,
                ex.getMessage()
        );
        throw new EvolutionApiException(HttpStatus.BAD_GATEWAY, SAFE_UPSTREAM_FAILURE_MESSAGE);
    }

    public String fetchQrCodeWithRetry(String instanceName) {
        Assert.hasText(instanceName, "Instance name must not be blank");
        return fetchQrCode(instanceName);
    }

    /** Logs out the live provider session without deleting SmartTijara or Evolution history. */
    public boolean logoutInstance(String instanceName) {
        Assert.hasText(instanceName, "Instance name must not be blank");
        try {
            restClient.delete()
                    .uri("/instance/logout/{instanceName}", instanceName)
                    .retrieve()
                    // A missing instance already satisfies the requested disconnected state.
                    .onStatus(status -> status.value() == 404, (request, response) -> {})
                    .toBodilessEntity();
            return true;
        } catch (Exception exception) {
            log.warn("Evolution logout not confirmed instance={} errorType={}",
                    instanceName, exception.getClass().getSimpleName());
            return false;
        }
    }

    public void deleteInstance(String instanceName) {
        Assert.hasText(instanceName, "Instance name must not be blank");

        log.info(
                "Scheduling Evolution instance deletion after grace period. instance={} delaySeconds={}",
                instanceName,
                DELETE_GRACE_PERIOD.toSeconds()
        );
        scheduleDeleteAttempt(instanceName, 1, DELETE_GRACE_PERIOD);
    }

    /**
     * Synchronously deletes an Evolution instance (no grace period).
     * Used during orphaned instance cleanup before creating a new instance,
     * to ensure the old instance is fully removed from the Evolution container's memory.
     */
    public void deleteInstanceSynchronous(String instanceName) {
        Assert.hasText(instanceName, "Instance name must not be blank");
        try {
            // Attempt best-effort logout first to clear Baileys session files on disk
            try {
                restClient.delete()
                        .uri("/instance/logout/{instanceName}", instanceName)
                        .retrieve()
                        .toBodilessEntity();
                log.info("Evolution instance logged out synchronously. instance={}", instanceName);
            } catch (Exception ex) {
                log.debug("Evolution instance logout skipped/ignored. instance={} error={}", instanceName, ex.getMessage());
            }

            executeDeleteInstance(instanceName);
            log.info("Evolution instance deleted synchronously. instance={}", instanceName);
        } catch (EvolutionApiException ex) {
            if (ex.status().value() == HttpStatus.NOT_FOUND.value()) {
                log.debug("Evolution instance already gone. instance={}", instanceName);
            } else {
                log.warn("Synchronous instance deletion failed. instance={} error={}", instanceName, ex.getMessage());
            }
        } catch (Exception ex) {
            log.warn("Synchronous instance deletion error. instance={} error={}", instanceName, ex.getMessage());
        }
    }

    private void scheduleDeleteAttempt(String instanceName, int attempt, Duration delay) {
        deleteScheduler.schedule(
                () -> deleteInstanceAttempt(instanceName, attempt),
                delay.toMillis(),
                TimeUnit.MILLISECONDS
        );
    }

    private void deleteInstanceAttempt(String instanceName, int attempt) {
        try {
            executeDeleteInstance(instanceName);
            log.info("Evolution instance deleted. instance={} attempt={}", instanceName, attempt);
        } catch (EvolutionApiException | ResourceAccessException ex) {
            if (attempt >= DELETE_MAX_ATTEMPTS) {
                recoverDeleteInstance(ex, instanceName);
                return;
            }

            Duration retryDelay = retryDelayFor(attempt);
            log.warn(
                    "Evolution instance deletion failed; scheduling retry. instance={} attempt={} nextAttempt={} delaySeconds={} error={}",
                    instanceName,
                    attempt,
                    attempt + 1,
                    retryDelay.toSeconds(),
                    ex.getMessage()
            );
            scheduleDeleteAttempt(instanceName, attempt + 1, retryDelay);
        } catch (Exception ex) {
            recoverDeleteInstance(ex, instanceName);
        }
    }

    private void executeDeleteInstance(String instanceName) {
        restClient.delete()
                .uri(DELETE_INSTANCE_PATH, instanceName)
                .retrieve()
                .onStatus(
                        status -> status.isError() && status.value() != HttpStatus.NOT_FOUND.value(),
                        this::handleDeleteError
                )
                .toBodilessEntity();
    }

    private Duration retryDelayFor(int failedAttempt) {
        long delayMillis = Math.round(DELETE_INITIAL_RETRY_DELAY.toMillis()
                * Math.pow(DELETE_RETRY_MULTIPLIER, failedAttempt - 1));
        return Duration.ofMillis(delayMillis);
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

    private static ThreadFactory deleteThreadFactory() {
        return runnable -> {
            Thread thread = new Thread(
                    runnable,
                    "evolution-delete-" + DELETE_THREAD_COUNTER.incrementAndGet()
            );
            thread.setDaemon(true);
            return thread;
        };
    }

    private void handleCreateError(HttpRequest request, ClientHttpResponse response) throws IOException {
        String detail = extractErrorDetail(response, "Failed to create WhatsApp instance.");
        if (response.getStatusCode().is5xxServerError()) {
            throw new RetryableEvolutionApiException(response.getStatusCode(), detail);
        }
        // 403/409 often mean a concurrent or pre-existing instance. They are
        // handled by the provisioning service immediately and must not burn all
        // retry attempts before the QR refresh fallback can run.
        throw new EvolutionApiException(response.getStatusCode(), detail);
    }

    private void handleDeleteError(HttpRequest request, ClientHttpResponse response) throws IOException {
        throw new EvolutionApiException(response.getStatusCode(), extractErrorDetail(response, "Failed to delete WhatsApp instance."));
    }

    private void handleQrFetchError(HttpRequest request, ClientHttpResponse response) throws IOException {
        String detail = extractErrorDetail(response, "Failed to fetch WhatsApp QR code.");
        if (StringUtils.hasText(detail)) {
            String lowerDetail = detail.toLowerCase(java.util.Locale.ROOT);
            if (lowerDetail.contains("already connected") || lowerDetail.contains("already_connected")
                    || lowerDetail.contains("open") || lowerDetail.contains("connected")) {
                throw new EvolutionInstanceAlreadyConnectedException(request.getURI().getPath());
            }
        }
        throw new EvolutionApiException(response.getStatusCode(), detail);
    }

    private String fetchQrCode(String instanceName) {
        for (int attempt = 1; attempt <= QR_FETCH_MAX_ATTEMPTS; attempt++) {
            JsonNode connectResponse = restClient.get()
                    .uri(CONNECT_INSTANCE_PATH, instanceName)
                    .retrieve()
                    .onStatus(HttpStatusCode::isError, this::handleQrFetchError)
                    .body(JsonNode.class);

            // Short-circuit: if the instance is already connected, throw specific exception
            // to allow the service to mark it as READY immediately.
            if (isConnectedInstance(connectResponse)) {
                log.info("Detected already connected instance during QR fetch. instance={} attempt={}", instanceName, attempt);
                throw new EvolutionInstanceAlreadyConnectedException(instanceName);
            }

            String qrCode = extractQrCodeBase64(connectResponse);
            if (StringUtils.hasText(qrCode)) {
                return qrCode;
            }

            if (attempt < QR_FETCH_MAX_ATTEMPTS) {
                log.info(
                        "Evolution QR code is not ready yet; retrying. instance={} attempt={} nextDelaySeconds={}",
                        instanceName,
                        attempt,
                        QR_FETCH_RETRY_DELAY.toSeconds()
                );
                sleepBeforeQrRetry(instanceName);
            }
        }

        throw new EvolutionApiException(HttpStatus.BAD_GATEWAY, "Evolution API did not return a QR code.");
    }

    private boolean isConnectedInstance(JsonNode responseBody) {
        if (responseBody == null || responseBody.isNull() || responseBody.isMissingNode()) {
            return false;
        }

        return isConnectedNode(responseBody)
                || isConnectedNode(responseBody.path("instance"))
                || isConnectedNode(responseBody.path("data"))
                || isConnectedNode(responseBody.path("data").path("instance"))
                || isConnectedNode(responseBody.path("response"))
                || isConnectedNode(responseBody.path("response").path("instance"));
    }

    private boolean isConnectedNode(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return false;
        }

        for (String field : new String[] {"state", "connectionStatus", "connection_state", "status", "connection_status"}) {
            JsonNode valueNode = node.get(field);
            if (valueNode != null && valueNode.isTextual() && isConnectedValue(valueNode.asText())) {
                return true;
            }
        }

        JsonNode messageNode = node.get("message");
        if (messageNode != null && messageNode.isTextual()) {
            String msg = messageNode.asText().toLowerCase(java.util.Locale.ROOT);
            if (msg.contains("already connected") || msg.contains("already_connected")) {
                return true;
            }
        }

        JsonNode connectedNode = node.get("connected");
        return connectedNode != null && connectedNode.isBoolean() && connectedNode.asBoolean();
    }

    /**
     * Checks the Evolution session state without conflating an unavailable or
     * malformed upstream response with a confirmed session disconnect.
     */
    public InstanceConnectionState getInstanceConnectionState(String instanceName) {
        Assert.hasText(instanceName, "Instance name must not be blank");
        try {
            JsonNode response = restClient.get()
                    .uri("/instance/connectionState/{instanceName}", instanceName)
                    .retrieve()
                    .body(JsonNode.class);
            return extractConnectionState(response);
        } catch (Exception exception) {
            log.warn("Failed to check WhatsApp instance connection state via Evolution API. instance={} error={}",
                    instanceName, exception.getMessage());
            return InstanceConnectionState.UNKNOWN;
        }
    }

    /**
     * Retained for provisioning flows that only need a positive connected
     * assertion. Safety-net callers must use {@link #getInstanceConnectionState(String)}.
     */
    public boolean isInstanceConnected(String instanceName) {
        return getInstanceConnectionState(instanceName) == InstanceConnectionState.CONNECTED;
    }

    /**
     * Checks if an instance already exists in Evolution API (whether connected or disconnected).
     * Returns true if connectionState is CONNECTED or DISCONNECTED.
     */
    public boolean doesInstanceExist(String instanceName) {
        InstanceConnectionState state = getInstanceConnectionState(instanceName);
        return state == InstanceConnectionState.CONNECTED || state == InstanceConnectionState.DISCONNECTED;
    }

    private InstanceConnectionState extractConnectionState(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return InstanceConnectionState.UNKNOWN;
        }

        for (JsonNode candidate : new JsonNode[] {
                node,
                node.path("instance"),
                node.path("data"),
                node.path("data").path("instance"),
                node.path("response"),
                node.path("response").path("instance")
        }) {
            InstanceConnectionState state = extractDirectConnectionState(candidate);
            if (state != InstanceConnectionState.UNKNOWN) {
                return state;
            }
        }
        return InstanceConnectionState.UNKNOWN;
    }

    private InstanceConnectionState extractDirectConnectionState(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return InstanceConnectionState.UNKNOWN;
        }

        for (String field : new String[] {"state", "connectionStatus", "connection_state", "status", "connection_status"}) {
            JsonNode valueNode = node.get(field);
            if (valueNode != null && valueNode.isTextual()) {
                String value = valueNode.asText();
                if (isConnectedValue(value)) {
                    return InstanceConnectionState.CONNECTED;
                }
                if (isDisconnectedValue(value)) {
                    return InstanceConnectionState.DISCONNECTED;
                }
            }
        }

        JsonNode connectedNode = node.get("connected");
        if (connectedNode != null && connectedNode.isBoolean()) {
            return connectedNode.asBoolean()
                    ? InstanceConnectionState.CONNECTED
                    : InstanceConnectionState.DISCONNECTED;
        }

        JsonNode messageNode = node.get("message");
        if (messageNode != null && messageNode.isTextual()) {
            String message = messageNode.asText().toLowerCase(java.util.Locale.ROOT);
            if (message.contains("already connected") || message.contains("already_connected")) {
                return InstanceConnectionState.CONNECTED;
            }
        }
        return InstanceConnectionState.UNKNOWN;
    }

    private boolean isConnectedValue(String value) {
        return "open".equalsIgnoreCase(value) || "connected".equalsIgnoreCase(value);
    }

    private boolean isDisconnectedValue(String value) {
        return "close".equalsIgnoreCase(value)
                || "closed".equalsIgnoreCase(value)
                || "disconnected".equalsIgnoreCase(value)
                || "logout".equalsIgnoreCase(value);
    }

    public enum InstanceConnectionState {
        CONNECTED,
        DISCONNECTED,
        /** The upstream could not be reached or did not provide an authoritative state. */
        UNKNOWN
    }

    private void sleepBeforeQrRetry(String instanceName) {
        try {
            TimeUnit.MILLISECONDS.sleep(QR_FETCH_RETRY_DELAY.toMillis());
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new EvolutionApiException(
                    HttpStatus.BAD_GATEWAY,
                    "Interrupted while waiting for WhatsApp QR code for instance " + instanceName + "."
            );
        }
    }

    private String extractQrCodeBase64(JsonNode responseBody) {
        String[] qrImagePointers = {
                "/qrcode/base64",
                "/qrcode/qrOrCode",
                "/base64",
                "/qrOrCode",
                "/data/Qrcode",
                "/data/qrCode",
                "/data/qrcode",
                "/data/base64",
                "/response/qrcode/base64",
                "/response/base64"
        };

        for (String pointer : qrImagePointers) {
            String qrCode = normalizeQrImageBase64(extractText(responseBody, pointer));
            if (StringUtils.hasText(qrCode)) {
                return qrCode;
            }
        }

        String legacyQrCode = normalizeQrImageBase64(extractText(responseBody, "/qrcode"));
        if (StringUtils.hasText(legacyQrCode)) {
            return legacyQrCode;
        }

        String[] qrPayloadPointers = {
                "/code",
                "/qrcode/code",
                "/qrcode/qrOrCode",
                "/qrOrCode",
                "/data/code",
                "/data/qrcode/code",
                "/response/code",
                "/response/qrcode/code",
                "/qrcode"
        };

        for (String pointer : qrPayloadPointers) {
            String qrPayload = extractText(responseBody, pointer);
            if (StringUtils.hasText(qrPayload)) {
                return renderQrPayloadAsBase64(qrPayload);
            }
        }

        return null;
    }

    private String normalizeQrImageBase64(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }

        String candidate = value.trim();
        int commaIndex = candidate.indexOf(',');
        if (candidate.regionMatches(true, 0, "data:image/", 0, "data:image/".length()) && commaIndex >= 0) {
            return candidate.substring(commaIndex + 1).trim();
        }

        return candidate.contains("@") ? null : candidate;
    }

    private String renderQrPayloadAsBase64(String qrPayload) {
        try {
            BufferedImage image = MatrixToImageWriter.toBufferedImage(
                    new QRCodeWriter().encode(qrPayload, BarcodeFormat.QR_CODE, QR_IMAGE_SIZE, QR_IMAGE_SIZE)
            );
            ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
            ImageIO.write(image, "PNG", outputStream);
            return Base64.getEncoder().encodeToString(outputStream.toByteArray());
        } catch (WriterException | IOException exception) {
            throw new EvolutionApiException(HttpStatus.BAD_GATEWAY, "Failed to render WhatsApp QR code.");
        }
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
