package com.smarttijara.conversation;

import com.smarttijara.security.AuthenticatedSeller;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/conversations")
@RequiredArgsConstructor
public class ConversationSseController {

    private final ConversationSseBroker conversationSseBroker;

    @GetMapping("/stream")
    public SseEmitter stream(@AuthenticationPrincipal AuthenticatedSeller authenticatedSeller) {
        UUID sellerId = requireSellerId(authenticatedSeller);
        return conversationSseBroker.register(sellerId);
    }

    private static UUID requireSellerId(AuthenticatedSeller authenticatedSeller) {
        if (authenticatedSeller == null || authenticatedSeller.sellerId() == null) {
            throw new IllegalArgumentException("Authenticated seller is required.");
        }
        return authenticatedSeller.sellerId();
    }
}
