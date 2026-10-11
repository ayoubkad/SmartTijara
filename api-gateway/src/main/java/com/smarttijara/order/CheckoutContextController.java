package com.smarttijara.order;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import java.util.Map;

@RestController
@RequiredArgsConstructor
public class CheckoutContextController {
    private final CheckoutContextService checkout;

    @PostMapping("/api/internal/conversations/checkout/prepare")
    public CheckoutContextService.ContextResponse prepare(@Valid @RequestBody CheckoutContextService.PrepareRequest request) {
        return checkout.prepare(request);
    }
    @PostMapping("/api/internal/conversations/checkout/review")
    public CheckoutContextService.ContextResponse review(@Valid @RequestBody CheckoutContextService.ReviewRequest request) {
        return checkout.review(request);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, String>> invalidCheckoutJson() {
        // Local to checkout: preserve the shared 400 contract without exposing parser/input values.
        return ResponseEntity.badRequest().body(Map.of("code", "VALIDATION_REJECTED"));
    }
}

