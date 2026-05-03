package com.smarttijara.webhook;

import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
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

    @PostMapping("/api/chat/webhook/{sellerId}")
    public ResponseEntity<Void> receiveWebhook(@PathVariable UUID sellerId,
                                               @RequestBody EvolutionWebhookPayload payload,
                                               HttpServletRequest request) {
        log.info("Received Evolution webhook payload sellerId={} event={}", sellerId, payload != null ? payload.event() : null);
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

        log.info("📩 Webhook received for seller [{}]. Event: {}", sellerId, payload != null ? payload.event() : null);
        messageProcessingService.processIncomingMessage(sellerId, payload);
        return ResponseEntity.ok().build();
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Void> handleMalformedPayload(HttpMessageNotReadableException exception) {
        log.warn("Malformed Evolution webhook payload received", exception);
        return ResponseEntity.ok().build();
    }

}
