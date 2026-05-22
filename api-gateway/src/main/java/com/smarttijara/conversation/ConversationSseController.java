package com.smarttijara.conversation;

import com.smarttijara.security.AuthenticatedSeller;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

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
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authenticated seller is required.");
        }
        return authenticatedSeller.sellerId();
    }
}
