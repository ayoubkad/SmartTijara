package com.smarttijara.ai;

import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.retry.annotation.Recover;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;

@Slf4j
@Component
public class AiServiceRecoveryHandler {

    private static final String GENERIC_AI_ERROR = "AI service request failed.";

    @Recover
    public AiModels.IngestResponse recoverIngest(
            Throwable t, AiModels.IngestRequest request) {
        log.error("AI Ingest Recovery triggered: {}", t.getMessage());
        if (t instanceof HttpServerErrorException ex) {
            String detail = sanitize(ex.getResponseBodyAsString());
            throw new AiServiceException(ex.getStatusCode(), detail);
        }
        throw new AiServiceException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "AI service error during ingest: " + sanitize(t.getMessage())
        );
    }

    @Recover
    public AiModels.ChatResponse recoverChat(
            Throwable t, AiModels.ChatRequest request) {
        log.error("AI Chat Recovery triggered: {}", t.getMessage());
        if (t instanceof HttpServerErrorException ex) {
            String detail = sanitize(ex.getResponseBodyAsString());
            throw new AiServiceException(ex.getStatusCode(), detail);
        }
        throw new AiServiceException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "AI service error during chat: " + sanitize(t.getMessage())
        );
    }

    private static String sanitize(String message) {
        return StringUtils.hasText(message) ? message : GENERIC_AI_ERROR;
    }
}
