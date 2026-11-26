package com.smarttijara.webhook;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.common.LogSanitizer;
import com.smarttijara.conversation.RealtimeDiagnostics;
import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@Slf4j
@RestController
@RequiredArgsConstructor
public class EvolutionWebhookController {

    private final MessageProcessingService messageProcessingService;
    private final EvolutionWebhookCredentialValidator webhookCredentialValidator;
    private final ObjectMapper objectMapper;

    @PostMapping("/api/chat/webhook/{sellerId}")
    public ResponseEntity<Void> receiveWebhook(@PathVariable UUID sellerId,
                                               @RequestBody String rawBody,
                                               HttpServletRequest request) {
        String sanitizedBody = rawBody.replaceAll(":\\s*undefined\\b", ": null");
        JsonNode rawNode;
        EvolutionWebhookPayload payload;
        try {
            rawNode = objectMapper.readTree(sanitizedBody);
            payload = objectMapper.treeToValue(rawNode, EvolutionWebhookPayload.class);
        } catch (Exception e) {
            log.warn("Failed to parse Evolution webhook payload sellerId={} error={}", sellerId, LogSanitizer.sanitize(e.getMessage()));
            return ResponseEntity.ok().build();
        }

        log.info("Received Evolution webhook payload sellerId={} event={}", sellerId, LogSanitizer.sanitize(payload != null ? payload.event() : null));
        if (!webhookCredentialValidator.validate(request, payload)) {
            if (log.isDebugEnabled()) {
                log.debug(
                        "Webhook credential hints sellerId={} payloadApiKeyPresent={} headerApiKeyPresent={} "
                                + "headerXApiKeyPresent={} headerWebhookSecretPresent={} queryWebhookSecretPresent={} "
                                + "authorizationPresent={}",
                        sellerId,
                        payload != null && StringUtils.hasText(payload.apiKey()),
                        StringUtils.hasText(request.getHeader("apikey")),
                        StringUtils.hasText(request.getHeader("x-api-key")),
                        StringUtils.hasText(request.getHeader(EvolutionWebhookCredentialValidator.WEBHOOK_SECRET_HEADER)),
                        StringUtils.hasText(request.getParameter(EvolutionWebhookCredentialValidator.WEBHOOK_SECRET_QUERY_PARAM)),
                        StringUtils.hasText(request.getHeader(HttpHeaders.AUTHORIZATION)));
            }
            log.warn("Webhook rejected — invalid Evolution credentials sellerId={}", sellerId);
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        log.info("📩 Webhook received for seller [{}]. Event: {}", sellerId, LogSanitizer.sanitize(payload != null ? payload.event() : null));

        Object receivedAt = request.getAttribute(RealtimeDiagnostics.RECEIVED_AT_ATTRIBUTE);
        MessageProcessingService.markMessageTiming("webhook_received_at", sellerId, payload,
                receivedAt instanceof Long value ? value : System.currentTimeMillis());

        // Pass the full raw webhook payload so downstream code can match each message by key.id.
        try {
            messageProcessingService.processIncomingMessage(sellerId, payload, rawNode,
                    java.time.Instant.ofEpochMilli(receivedAt instanceof Long value ? value : System.currentTimeMillis()));
        } catch (TaskRejectedException rejected) {
            // Explicit overload response lets Evolution retry instead of forcing
            // the servlet thread to execute webhook work via CallerRunsPolicy.
            log.warn("Webhook worker pool saturated sellerId={}", sellerId);
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        }
        return ResponseEntity.ok().build();
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Void> handleMalformedPayload(HttpMessageNotReadableException exception) {
        log.warn("Malformed Evolution webhook payload received", exception);
        return ResponseEntity.ok().build();
    }

}
