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
            HttpServerErrorException ex, AiModels.IngestRequest request) {
        String detail = sanitize(ex.getResponseBodyAsString());
        throw new AiServiceException(ex.getStatusCode(), detail);
    }

    @Recover
    public AiModels.IngestResponse recoverIngest(
            ResourceAccessException ex, AiModels.IngestRequest request) {
        throw new AiServiceException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "AI service is unreachable: " + sanitize(ex.getMessage())
        );
    }

    @Recover
    public AiModels.ChatResponse recoverChat(
            HttpServerErrorException ex, AiModels.ChatRequest request) {
        String detail = sanitize(ex.getResponseBodyAsString());
        throw new AiServiceException(ex.getStatusCode(), detail);
    }

    @Recover
    public AiModels.ChatResponse recoverChat(
            ResourceAccessException ex, AiModels.ChatRequest request) {
        throw new AiServiceException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "AI service is unreachable: " + sanitize(ex.getMessage())
        );
    }

    private static String sanitize(String message) {
        return StringUtils.hasText(message) ? message : GENERIC_AI_ERROR;
    }
}
