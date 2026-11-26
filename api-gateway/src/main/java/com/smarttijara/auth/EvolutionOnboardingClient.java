package com.smarttijara.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.config.EvolutionApiProperties;
import com.smarttijara.event.OrphanedInstanceEvent;
import com.smarttijara.exception.EvolutionApiException;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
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

    public enum InstanceConnectionState {
        CONNECTED,
        DISCONNECTED,
        /** The upstream could not be reached or did not provide an authoritative state. */
        UNKNOWN
    }

    private record InstanceTarget(String instanceName) {}

    private record DeleteAttempt(InstanceTarget target, int attempt) {
        Duration nextRetryDelay() {
            long delayMillis = Math.round(DELETE_INITIAL_RETRY_DELAY.toMillis()
                    * Math.pow(DELETE_RETRY_MULTIPLIER, attempt - 1));
            return Duration.ofMillis(delayMillis);
        }
    }

    private record CreateInstanceRequest(String instanceName, boolean qrcode, String integration) {}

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
        if (StringUtils.hasText(qrCode)) return qrCode;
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
        return EvolutionPayloadExtractor.extractQrCodeBase64(createResponse);
    }

    @Recover
    public String recoverCreateInstance(EvolutionApiException ex, String instanceName) {
        if (isExistingInstanceConvergence(ex)) {
            log.info("Evolution instance creation returned status {} (existing instance convergence). Re-throwing for fallback. instance={}",
                    ex.status().value(), instanceName);
            throw ex;
        }
        log.error("Failed to create Evolution instance after retries. instance={} status={} error={}",
                instanceName, ex.status(), ex.getMessage());
        throw new EvolutionApiException(HttpStatus.BAD_GATEWAY, SAFE_UPSTREAM_FAILURE_MESSAGE);
    }

    private static boolean isExistingInstanceConvergence(EvolutionApiException ex) {
        if (ex.status() == null) return false;
        int statusValue = ex.status().value();
        return statusValue == HttpStatus.CONFLICT.value() || statusValue == HttpStatus.FORBIDDEN.value();
    }

    @Recover
    public String recoverCreateInstance(ResourceAccessException ex, String instanceName) {
        log.error("Failed to create Evolution instance due to network/timeout error after retries. instance={} error={}",
                instanceName, ex.getMessage());
        throw new EvolutionApiException(HttpStatus.BAD_GATEWAY, SAFE_UPSTREAM_FAILURE_MESSAGE);
    }

    @Recover
    public String recoverCreateInstance(Exception ex, String instanceName) {
        log.error("Failed to create Evolution instance due to unexpected error after retries. instance={} error={}",
                instanceName, ex.getMessage());
        throw new EvolutionApiException(HttpStatus.BAD_GATEWAY, SAFE_UPSTREAM_FAILURE_MESSAGE);
    }

    public String fetchQrCodeWithRetry(String instanceName) {
        Assert.hasText(instanceName, "Instance name must not be blank");
        return fetchQrCode(new InstanceTarget(instanceName));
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
        log.info("Scheduling Evolution instance deletion after grace period. instance={} delaySeconds={}",
                instanceName, DELETE_GRACE_PERIOD.toSeconds());
        scheduleDeleteAttempt(new DeleteAttempt(new InstanceTarget(instanceName), 1), DELETE_GRACE_PERIOD);
    }

    /**
     * Synchronously deletes an Evolution instance (no grace period).
     * Used during orphaned instance cleanup before creating a new instance,
     * to ensure the old instance is fully removed from the Evolution container's memory.
     */
    public void deleteInstanceSynchronous(String instanceName) {
        Assert.hasText(instanceName, "Instance name must not be blank");
        var target = new InstanceTarget(instanceName);
        try {
            logoutBestEffortSync(target);
            executeDeleteInstance(target);
            log.info("Evolution instance deleted synchronously. instance={}", instanceName);
        } catch (EvolutionApiException ex) {
            logSyncDeleteApiError(target, ex);
        } catch (Exception ex) {
            log.warn("Synchronous instance deletion error. instance={} error={}", instanceName, ex.getMessage());
        }
    }

    private void logoutBestEffortSync(InstanceTarget target) {
        // Attempt best-effort logout first to clear Baileys session files on disk
        try {
            restClient.delete()
                    .uri("/instance/logout/{instanceName}", target.instanceName())
                    .retrieve()
                    .toBodilessEntity();
            log.info("Evolution instance logged out synchronously. instance={}", target.instanceName());
        } catch (Exception ex) {
            log.debug("Evolution instance logout skipped/ignored. instance={} error={}",
                    target.instanceName(), ex.getMessage());
        }
    }

    private static void logSyncDeleteApiError(InstanceTarget target, EvolutionApiException ex) {
        if (ex.status().value() == HttpStatus.NOT_FOUND.value()) {
            log.debug("Evolution instance already gone. instance={}", target.instanceName());
            return;
        }
        log.warn("Synchronous instance deletion failed. instance={} error={}",
                target.instanceName(), ex.getMessage());
    }

    private void scheduleDeleteAttempt(DeleteAttempt attempt, Duration delay) {
        deleteScheduler.schedule(
                () -> deleteInstanceAttempt(attempt),
                delay.toMillis(),
                TimeUnit.MILLISECONDS);
    }

    private void deleteInstanceAttempt(DeleteAttempt attempt) {
        try {
            executeDeleteInstance(attempt.target());
            log.info("Evolution instance deleted. instance={} attempt={}",
                    attempt.target().instanceName(), attempt.attempt());
        } catch (EvolutionApiException | ResourceAccessException ex) {
            handleRetryableDeleteFailure(attempt, ex);
        } catch (Exception ex) {
            recoverDeleteInstance(ex, attempt.target().instanceName());
        }
    }

    private void handleRetryableDeleteFailure(DeleteAttempt attempt, RuntimeException ex) {
        if (attempt.attempt() >= DELETE_MAX_ATTEMPTS) {
            recoverDeleteInstance(ex, attempt.target().instanceName());
            return;
        }
        Duration retryDelay = attempt.nextRetryDelay();
        log.warn("Evolution instance deletion failed; scheduling retry. instance={} attempt={} nextAttempt={} delaySeconds={} error={}",
                attempt.target().instanceName(), attempt.attempt(), attempt.attempt() + 1,
                retryDelay.toSeconds(), ex.getMessage());
        scheduleDeleteAttempt(new DeleteAttempt(attempt.target(), attempt.attempt() + 1), retryDelay);
    }

    private void executeDeleteInstance(InstanceTarget target) {
        restClient.delete()
                .uri(DELETE_INSTANCE_PATH, target.instanceName())
                .retrieve()
                .onStatus(this::isDeleteFailureStatus, this::handleDeleteError)
                .toBodilessEntity();
    }

    private boolean isDeleteFailureStatus(HttpStatusCode status) {
        return status.isError() && status.value() != HttpStatus.NOT_FOUND.value();
    }

    @Recover
    public void recoverDeleteInstance(Exception ex, String instanceName) {
        log.error("CRITICAL: ORPHANED_WHATSAPP_INSTANCE — manual cleanup required. instance={} error={}",
                instanceName, ex.getMessage());
        eventPublisher.publishEvent(new OrphanedInstanceEvent(instanceName));
        // Do NOT rethrow — compensation is best-effort.
    }

    private static ThreadFactory deleteThreadFactory() {
        return runnable -> {
            Thread thread = new Thread(runnable, "evolution-delete-" + DELETE_THREAD_COUNTER.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }

    private void handleCreateError(HttpRequest request, ClientHttpResponse response) throws IOException {
        var detail = EvolutionPayloadExtractor.extractErrorDetail(
                new EvolutionPayloadExtractor.ErrorDetailRequest(
                        objectMapper, response, "Failed to create WhatsApp instance."));
        if (response.getStatusCode().is5xxServerError()) {
            throw new RetryableEvolutionApiException(response.getStatusCode(), detail.text());
        }
        // 403/409 often mean a concurrent or pre-existing instance. They are
        // handled by the provisioning service immediately and must not burn all
        // retry attempts before the QR refresh fallback can run.
        throw new EvolutionApiException(response.getStatusCode(), detail.text());
    }

    private void handleDeleteError(HttpRequest request, ClientHttpResponse response) throws IOException {
        var detail = EvolutionPayloadExtractor.extractErrorDetail(
                new EvolutionPayloadExtractor.ErrorDetailRequest(
                        objectMapper, response, "Failed to delete WhatsApp instance."));
        throw new EvolutionApiException(response.getStatusCode(), detail.text());
    }

    private void handleQrFetchError(HttpRequest request, ClientHttpResponse response) throws IOException {
        var detail = EvolutionPayloadExtractor.extractErrorDetail(
                new EvolutionPayloadExtractor.ErrorDetailRequest(
                        objectMapper, response, "Failed to fetch WhatsApp QR code."));
        if (detail.indicatesAlreadyConnected()) {
            throw new EvolutionInstanceAlreadyConnectedException(request.getURI().getPath());
        }
        throw new EvolutionApiException(response.getStatusCode(), detail.text());
    }

    private String fetchQrCode(InstanceTarget target) {
        for (int attempt = 1; attempt <= QR_FETCH_MAX_ATTEMPTS; attempt++) {
            JsonNode connectResponse = fetchConnectPayload(target);
            // Short-circuit: if the instance is already connected, throw specific exception
            // to allow the service to mark it as READY immediately.
            if (EvolutionPayloadExtractor.isConnectedInstance(connectResponse)) {
                log.info("Detected already connected instance during QR fetch. instance={} attempt={}",
                        target.instanceName(), attempt);
                throw new EvolutionInstanceAlreadyConnectedException(target.instanceName());
            }
            String qrCode = EvolutionPayloadExtractor.extractQrCodeBase64(connectResponse);
            if (StringUtils.hasText(qrCode)) return qrCode;
            waitBeforeNextQrAttempt(target, attempt);
        }
        throw new EvolutionApiException(HttpStatus.BAD_GATEWAY, "Evolution API did not return a QR code.");
    }

    private JsonNode fetchConnectPayload(InstanceTarget target) {
        return restClient.get()
                .uri(CONNECT_INSTANCE_PATH, target.instanceName())
                .retrieve()
                .onStatus(HttpStatusCode::isError, this::handleQrFetchError)
                .body(JsonNode.class);
    }

    private void waitBeforeNextQrAttempt(InstanceTarget target, int attempt) {
        if (attempt >= QR_FETCH_MAX_ATTEMPTS) return;
        log.info("Evolution QR code is not ready yet; retrying. instance={} attempt={} nextDelaySeconds={}",
                target.instanceName(), attempt, QR_FETCH_RETRY_DELAY.toSeconds());
        sleepBeforeQrRetry(target);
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
            return EvolutionPayloadExtractor.extractConnectionState(response);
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

    private void sleepBeforeQrRetry(InstanceTarget target) {
        try {
            TimeUnit.MILLISECONDS.sleep(QR_FETCH_RETRY_DELAY.toMillis());
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new EvolutionApiException(
                    HttpStatus.BAD_GATEWAY,
                    "Interrupted while waiting for WhatsApp QR code for instance " + target.instanceName() + ".");
        }
    }
}
