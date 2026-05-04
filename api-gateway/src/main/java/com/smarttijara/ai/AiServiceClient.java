package com.smarttijara.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpRequest;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.retry.annotation.Backoff;
import org.springframework.retry.annotation.Recover;
import org.springframework.retry.annotation.Retryable;
import org.springframework.stereotype.Service;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

@Slf4j
@Service
public class AiServiceClient {

    private static final String INGEST_PATH = "/ingest";
    private static final String CHAT_PATH = "/chat";
    private static final String GENERIC_AI_ERROR = "AI service request failed.";

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    @SuppressWarnings("unused")
    private final AiServiceRecoveryHandler recoveryHandler;

    public AiServiceClient(AiServiceProperties properties,
                           RestClient.Builder restClientBuilder,
                           ObjectMapper objectMapper,
                           AiServiceRecoveryHandler recoveryHandler) {
        this.objectMapper = objectMapper;
        this.recoveryHandler = recoveryHandler;

        org.springframework.http.client.SimpleClientHttpRequestFactory factory = new org.springframework.http.client.SimpleClientHttpRequestFactory();
        factory.setConnectTimeout((int) properties.connectTimeout().toMillis());
        factory.setReadTimeout((int) properties.readTimeout().toMillis());

        this.restClient = restClientBuilder
                .baseUrl(properties.baseUrl())
                .requestFactory(factory)
                .build();
    }

    @Retryable(
            retryFor = {ResourceAccessException.class, HttpServerErrorException.class},
            maxAttempts = 2,
            backoff = @Backoff(delay = 200)
    )
    public AiModels.IngestResponse ingestProduct(AiModels.IngestRequest request) {
        Assert.notNull(request, "Ingest request must not be null");
        long startedAtNanos = System.nanoTime();

        try {
            return restClient.post()
                    .uri(INGEST_PATH)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .retrieve()
                    .onStatus(HttpStatusCode::is4xxClientError, this::handleClientError)
                    .onStatus(HttpStatusCode::is5xxServerError, this::handleServerError)
                    .body(AiModels.IngestResponse.class);
        } finally {
            log.info("AI Ingest completed in {} ms", elapsedMillis(startedAtNanos));
        }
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
            restClient.delete()
                    .uri(INGEST_PATH + "/{sellerId}/{productId}", sellerId, productId)
                    .retrieve()
                    .onStatus(HttpStatusCode::is4xxClientError, this::handleClientError)
                    .onStatus(HttpStatusCode::is5xxServerError, this::handleServerError)
                    .toBodilessEntity();
        } finally {
            log.info("AI Delete completed in {} ms", elapsedMillis(startedAtNanos));
        }
    }

    @Retryable(
            retryFor = {ResourceAccessException.class, HttpServerErrorException.class},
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

    private void handleClientError(HttpRequest request, ClientHttpResponse response) throws IOException {
        throw toAiServiceException(response);
    }

    private void handleServerError(HttpRequest request, ClientHttpResponse response) throws IOException {
        throw toHttpServerErrorException(response);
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
}
