package com.smarttijara.order;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class WhatsAppPurchaseController {
    private final WhatsAppPurchaseService purchases;

    @PostMapping("/api/internal/conversations/whatsapp/purchase/context")
    public WhatsAppPurchaseService.Response context(@Valid @RequestBody WhatsAppPurchaseService.ContextRequest request) {
        return purchases.context(request);
    }
    @PostMapping("/api/internal/conversations/whatsapp/purchase/quote")
    public WhatsAppPurchaseService.Response quote(@Valid @RequestBody WhatsAppPurchaseService.QuoteRequest request) {
        return purchases.quote(request);
    }
    @PostMapping("/api/internal/conversations/whatsapp/purchase/review")
    public WhatsAppPurchaseService.Response review(@Valid @RequestBody WhatsAppPurchaseService.ReviewRequest request) {
        return purchases.review(request);
    }
}
