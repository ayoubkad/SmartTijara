package com.smarttijara.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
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
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

@Slf4j
@Service
@RequiredArgsConstructor
public class AiServiceClient {

    private static final String INGEST_PATH = "/ingest";
    private static final String CHAT_PATH = "/chat";
    private static final String GENERIC_AI_ERROR = "AI service request failed.";

    private final RestClient restClient;
    private final ObjectMapper objectMapper;

    public AiServiceClient(AiServiceProperties properties, ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;

        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(properties.connectTimeout())
                .build();

        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(properties.readTimeout());

        this.restClient = RestClient.builder()
                .baseUrl(properties.baseUrl())
                .requestFactory(requestFactory)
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

    @Recover
    public AiModels.IngestResponse recoverIngest(HttpServerErrorException exception, AiModels.IngestRequest request) {
        throw toAiServiceException(exception);
    }

    @Recover
    public AiModels.IngestResponse recoverIngest(ResourceAccessException exception, AiModels.IngestRequest request) {
        throw new AiServiceException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "AI service is unreachable: " + safeMessage(exception.getMessage())
        );
    }

    @Recover
    public AiModels.ChatResponse recoverChat(HttpServerErrorException exception, AiModels.ChatRequest request) {
        throw toAiServiceException(exception);
    }

    @Recover
    public AiModels.ChatResponse recoverChat(ResourceAccessException exception, AiModels.ChatRequest request) {
        throw new AiServiceException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "AI service is unreachable: " + safeMessage(exception.getMessage())
        );
    }

    private void handleClientError(HttpRequest request, ClientHttpResponse response) throws IOException {
        throw toAiServiceException(response);
    }

    private void handleServerError(HttpRequest request, ClientHttpResponse response) throws IOException {
        throw toHttpServerErrorException(response);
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

    private AiServiceException toAiServiceException(HttpServerErrorException exception) {
        String detail = extractDetail(exception.getResponseBodyAsByteArray());
        return new AiServiceException(exception.getStatusCode(), detail);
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

    private static String safeMessage(String message) {
        return StringUtils.hasText(message) ? message : GENERIC_AI_ERROR;
    }
}
