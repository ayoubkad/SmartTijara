package com.smarttijara.webhook;

import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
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

    @PostMapping("/api/chat/webhook/{sellerId}")
    public ResponseEntity<Void> receiveWebhook(@PathVariable UUID sellerId,
                                               @RequestBody EvolutionWebhookPayload payload) {
        messageProcessingService.processIncomingMessage(sellerId, payload);
        return ResponseEntity.ok().build();
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Void> handleMalformedPayload(HttpMessageNotReadableException exception) {
        log.warn("Malformed Evolution webhook payload received", exception);
        return ResponseEntity.ok().build();
    }
}
