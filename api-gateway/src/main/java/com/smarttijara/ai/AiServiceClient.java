package com.smarttijara.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.config.GatewaySecurityProperties;
import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpRequest;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.lang.Nullable;
import org.springframework.retry.annotation.Backoff;
import org.springframework.retry.annotation.Recover;
import org.springframework.retry.annotation.Retryable;
import org.springframework.stereotype.Service;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

@Service
public class AiServiceClient {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(AiServiceClient.class);

    private static final String INGEST_PATH = "/ingest";
    private static final String INGEST_BATCH_PATH = "/ingest/batch";
    private static final String CHAT_PATH = "/chat";
    private static final String GENERIC_AI_ERROR = "AI service request failed.";

    private final RestClient restClient;        // chat-tier (tight read-timeout)
    private final RestClient ingestRestClient;  // ingest-tier (longer read-timeout)
    private final ObjectMapper objectMapper;
    @SuppressWarnings("unused")
    private final AiServiceRecoveryHandler recoveryHandler;

    public AiServiceClient(AiServiceProperties properties,
                           RestClient.Builder restClientBuilder,
                           ObjectMapper objectMapper,
                           AiServiceRecoveryHandler recoveryHandler) {
        this(properties, restClientBuilder, objectMapper, recoveryHandler, null);
    }

    @Autowired
    public AiServiceClient(AiServiceProperties properties,
                           RestClient.Builder restClientBuilder,
                           ObjectMapper objectMapper,
                           AiServiceRecoveryHandler recoveryHandler,
                           @Nullable GatewaySecurityProperties securityProperties) {
        this.objectMapper = objectMapper;
        this.recoveryHandler = recoveryHandler;

        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(properties.connectTimeout())
                // FastAPI/Uvicorn is HTTP/1.1. A JDK cleartext h2c upgrade can
                // lose its POST body there and return a misleading validation 422.
                .version(HttpClient.Version.HTTP_1_1)
                .build();
        GatewaySecurityProperties.InternalApiProperties internalApi =
                securityProperties != null ? securityProperties.internalApi() : null;
        this.restClient = buildClient(restClientBuilder.clone(), httpClient, properties,
                properties.readTimeout(), internalApi);
        this.ingestRestClient = buildClient(restClientBuilder.clone(), httpClient, properties,
                properties.ingestReadTimeout() != null
                        ? properties.ingestReadTimeout()
                        : properties.readTimeout(), internalApi);
    }

    private static RestClient buildClient(RestClient.Builder builder,
                                          HttpClient httpClient,
                                          AiServiceProperties properties,
                                          java.time.Duration readTimeout,
                                          @Nullable GatewaySecurityProperties.InternalApiProperties internalApi) {
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(readTimeout);
        RestClient.Builder configured = builder
                .baseUrl(properties.baseUrl())
                .requestFactory(factory);
        if (internalApi != null
                && StringUtils.hasText(internalApi.headerName())
                && StringUtils.hasText(internalApi.secret())) {
            configured.defaultHeader(internalApi.headerName(), internalApi.secret());
        }
        return configured.build();
    }

    @io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker(
            name = "aiIngest",
            fallbackMethod = "ingestCircuitFallback"
    )
    @Retryable(
            retryFor = {ResourceAccessException.class, HttpServerErrorException.class},
            maxAttempts = 2,
            backoff = @Backoff(delay = 200)
    )
    public AiModels.IngestResponse ingestProduct(AiModels.IngestRequest request) {
        Assert.notNull(request, "Ingest request must not be null");
        long startedAtNanos = System.nanoTime();

        try {
            return ingestRestClient.post()
                    .uri(INGEST_PATH)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .retrieve()
                    .onStatus(HttpStatusCode::is4xxClientError, this::handleClientError)
                    .onStatus(HttpStatusCode::is5xxServerError, this::handleServerError)
                    .body(AiModels.IngestResponse.class);
        } catch (RuntimeException failure) {
            logIngestFailure("ingest", 1, startedAtNanos, failure);
            throw failure;
        } finally {
            log.info("AI Ingest completed in {} ms", elapsedMillis(startedAtNanos));
        }
    }

    @io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker(
            name = "aiIngest",
            fallbackMethod = "batchIngestCircuitFallback"
    )
    @Retryable(
            retryFor = {ResourceAccessException.class, HttpServerErrorException.class},
            maxAttempts = 2,
            backoff = @Backoff(delay = 200)
    )
    public AiModels.BatchIngestResponse ingestProductBatch(AiModels.BatchIngestRequest request) {
        Assert.notNull(request, "Batch ingest request must not be null");
        Assert.notEmpty(request.items(), "Batch ingest must contain at least one item");
        long startedAtNanos = System.nanoTime();

        try {
            return ingestRestClient.post()
                    .uri(INGEST_BATCH_PATH)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .retrieve()
                    .onStatus(HttpStatusCode::is4xxClientError, this::handleClientError)
                    .onStatus(HttpStatusCode::is5xxServerError, this::handleServerError)
                    .body(AiModels.BatchIngestResponse.class);
        } catch (RuntimeException failure) {
            logIngestFailure("batch_ingest", request.items().size(), startedAtNanos, failure);
            throw failure;
        } finally {
            log.info("AI Ingest batch completed size={} in {} ms",
                    request.items().size(), elapsedMillis(startedAtNanos));
        }
    }

    @SuppressWarnings("unused")
    public AiModels.IngestResponse ingestCircuitFallback(AiModels.IngestRequest request, Throwable t) {
        log.warn("aiIngest circuit fallback engaged productId={} {}",
                request.productId(), AiFailureDiagnostics.describe(t).safeSummary());
        // Return a failed response that the listener can handle (mark as FAILED/PENDING)
        return new AiModels.IngestResponse("error", GENERIC_AI_ERROR, null);
    }

    @SuppressWarnings("unused")
    public AiModels.BatchIngestResponse batchIngestCircuitFallback(AiModels.BatchIngestRequest request, Throwable t) {
        log.warn("batchIngest circuit fallback engaged size={} {}",
                request.items().size(), AiFailureDiagnostics.describe(t).safeSummary());
        return new AiModels.BatchIngestResponse(0, 0, 
                request.items().stream().map(AiModels.IngestRequest::productId).toList());
    }

    @Retryable(
            retryFor = {ResourceAccessException.class, HttpServerErrorException.class},
            maxAttempts = 2,
            backoff = @Backoff(delay = 200)
    )
    public void deleteProduct(UUID sellerId, String productId) {
        Assert.notNull(sellerId, "SellerId must not be null");
        Assert.hasText(productId, "ProductId must not be empty");
        long startedAtNanos = System.nanoTime();

        try {
            ingestRestClient.delete()
                    .uri(INGEST_PATH + "/{sellerId}/{productId}", sellerId, productId)
                    .retrieve()
                    .onStatus(HttpStatusCode::is4xxClientError, this::handleClientError)
                    .onStatus(HttpStatusCode::is5xxServerError, this::handleServerError)
                    .toBodilessEntity();
        } finally {
            log.info("AI Delete completed in {} ms", elapsedMillis(startedAtNanos));
        }
    }

    /**
     * Webhook-critical chat call. Wrapped by Resilience4j circuit breaker
     * (config: smarttijara.ai-chat) which opens after a sustained failure rate
     * and short-circuits to {@link #chatCircuitFallback} so worker threads are
     * never blocked waiting on a dead FastAPI.
     *
     * NOTE: We deliberately do NOT @Retry on 5xx here — FastAPI already retries
     * Gemini internally. A second 25s wait from this layer would compound the
     * blast radius. We still retry on transient I/O via Spring Retry below
     * (single attempt + 200 ms backoff is enough).
     */
    @io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker(
            name = "aiChat",
            fallbackMethod = "chatCircuitFallback"
    )
    @Retryable(
            retryFor = {ResourceAccessException.class},
            maxAttempts = 2,
            backoff = @Backoff(delay = 200)
    )
    public AiModels.ChatResponse chat(AiModels.ChatRequest request) {
        Assert.notNull(request, "Chat request must not be null");
        long startedAtNanos = System.nanoTime();

        try {
            return restClient.post()
                    .uri(CHAT_PATH)
                    .contentType(MediaType.APPLICATION_JSON)
                .body(request)
                .retrieve()
                .onStatus(HttpStatusCode::is4xxClientError, this::handleClientError)
                .onStatus(HttpStatusCode::is5xxServerError, this::handleServerError)
                .body(AiModels.ChatResponse.class);
        } finally {
            log.info("AI Chat completed in {} ms", elapsedMillis(startedAtNanos));
        }
    }

    /**
     * Circuit-breaker fallback. Invoked when the breaker is OPEN or when the
     * underlying call throws. Returns a graceful apology to the buyer instead
     * of propagating exceptions that would leave the webhook silent. We return
     * (not throw) so MessageProcessingService still sends *something* on
     * WhatsApp — silence is the worst UX.
     *
     * Client-side validation errors (4xx wrapped in AiServiceException) keep
     * their normal exception path so callers can handle them differently.
     */
    @SuppressWarnings("unused")
    public AiModels.ChatResponse chatCircuitFallback(AiModels.ChatRequest request, Throwable t) {
        if (t instanceof AiServiceException ase
                && ase.status() != null
                && ase.status().is4xxClientError()) {
            throw ase;
        }
        log.warn("aiChat circuit fallback engaged sellerId={} errorType={}",
                request.sellerId(), t.getClass().getSimpleName());
        return new AiModels.ChatResponse(
                "سمح ليا خويا، النظام كيخدم بالزاف دابا. عاود جرب من بعد دقائق ⏳",
                null,
                java.util.List.of()
        );
    }

    private void handleClientError(HttpRequest request, ClientHttpResponse response) throws IOException {
        throw toAiServiceException(response);
    }

    private void handleServerError(HttpRequest request, ClientHttpResponse response) throws IOException {
        throw toHttpServerErrorException(response);
    }

    @Recover
    public AiModels.BatchIngestResponse recoverBatchIngest(
            RuntimeException exception, AiModels.BatchIngestRequest request) {
        // A compatible recovery method prevents Spring Retry from replacing the
        // final transport/HTTP error with "Cannot locate recovery method".
        // The circuit breaker must observe the original configured error type.
        throw exception;
    }

    @Recover
    public AiModels.IngestResponse recoverIngest(
            HttpServerErrorException ex, AiModels.IngestRequest request) {
        return recoveryHandler.recoverIngest(ex, request);
    }

    @Recover
    public AiModels.IngestResponse recoverIngest(
            ResourceAccessException ex, AiModels.IngestRequest request) {
        return recoveryHandler.recoverIngest(ex, request);
    }

    @Recover
    public AiModels.ChatResponse recoverChat(
            HttpServerErrorException ex, AiModels.ChatRequest request) {
        return recoveryHandler.recoverChat(ex, request);
    }

    @Recover
    public AiModels.ChatResponse recoverChat(
            ResourceAccessException ex, AiModels.ChatRequest request) {
        return recoveryHandler.recoverChat(ex, request);
    }

    @Recover
    public AiModels.IngestResponse recoverIngest(
            AiServiceException ex, AiModels.IngestRequest request) {
        throw ex;
    }

    @Recover
    public AiModels.ChatResponse recoverChat(
            AiServiceException ex, AiModels.ChatRequest request) {
        throw ex;
    }

    private AiServiceException toAiServiceException(ClientHttpResponse response) throws IOException {
        HttpStatusCode status = response.getStatusCode();
        byte[] responseBody = response.getBody().readAllBytes();
        return new AiServiceException(status, extractDetail(responseBody));
    }

    private HttpServerErrorException toHttpServerErrorException(ClientHttpResponse response) throws IOException {
        HttpStatusCode status = response.getStatusCode();
        byte[] responseBody = response.getBody().readAllBytes();
        String detail = extractDetail(responseBody);

        return HttpServerErrorException.create(
                status,
                detail,
                response.getHeaders(),
                responseBody,
                StandardCharsets.UTF_8
        );
    }

    private String extractDetail(byte[] responseBody) {
        if (responseBody == null || responseBody.length == 0) {
            return GENERIC_AI_ERROR;
        }

        Object parsedError = tryParseError(responseBody);
        if (parsedError instanceof AiModels.FastApiErrorResponse fastApiError
                && StringUtils.hasText(fastApiError.detail())) {
            return fastApiError.detail().trim();
        }

        String rawBody = new String(responseBody, StandardCharsets.UTF_8).trim();
        return StringUtils.hasText(rawBody) ? rawBody : GENERIC_AI_ERROR;
    }

    private Object tryParseError(byte[] responseBody) {
        try {
            return objectMapper.readValue(responseBody, AiModels.FastApiErrorResponse.class);
        } catch (IOException ignored) {
            return null;
        }
    }

    private static long elapsedMillis(long startedAtNanos) {
        return (System.nanoTime() - startedAtNanos) / 1_000_000;
    }

    private static void logIngestFailure(String operation, int size, long startedAtNanos, Throwable failure) {
        log.warn("ai_ingest_request_failed operation={} size={} latency_ms={} {}",
                operation, size, elapsedMillis(startedAtNanos), AiFailureDiagnostics.describe(failure).safeSummary());
    }
}
