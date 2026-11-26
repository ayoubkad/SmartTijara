package com.smarttijara.conversation;

import com.smarttijara.security.AuthenticatedSeller;
import jakarta.validation.Valid;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/conversations")
@RequiredArgsConstructor
public class ConversationController {

    private final ConversationService conversationService;

    @GetMapping
    public Page<ConversationDTOs.ConversationSummary> list(
            @AuthenticationPrincipal AuthenticatedSeller authenticatedSeller,
            @RequestParam(defaultValue = "ALL") String status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String channel
    ) {
        return conversationService.list(requireSellerId(authenticatedSeller), status, page, size, channel);
    }

    @GetMapping("/counts")
    public ConversationDTOs.ConversationCounts counts(
            @AuthenticationPrincipal AuthenticatedSeller authenticatedSeller,
            @RequestParam(required = false) String channel
    ) {
        return conversationService.counts(requireSellerId(authenticatedSeller), channel);
    }

    @GetMapping("/{conversationId}")
    public ConversationDTOs.ConversationDetail detail(
            @AuthenticationPrincipal AuthenticatedSeller authenticatedSeller,
            @PathVariable UUID conversationId,
            @RequestParam(required = false) String before,
            @RequestParam(defaultValue = "20") int limit
    ) {
        return conversationService.detail(requireSellerId(authenticatedSeller), conversationId, before, limit);
    }

    @PostMapping("/{conversationId}/takeover")
    public ConversationDTOs.ConversationSummary takeover(
            @AuthenticationPrincipal AuthenticatedSeller authenticatedSeller,
            @PathVariable UUID conversationId
    ) {
        return conversationService.takeover(requireSellerId(authenticatedSeller), conversationId);
    }

    @PostMapping("/{conversationId}/send")
    public ConversationDTOs.ConversationSummary sendMessage(
            @AuthenticationPrincipal AuthenticatedSeller authenticatedSeller,
            @PathVariable UUID conversationId,
            @Valid @RequestBody ConversationDTOs.SendMessageRequest request
    ) {
        return conversationService.sendMessage(requireSellerId(authenticatedSeller), conversationId, request.message(), request.clientSideCorrelationId());
    }

    @PostMapping("/{conversationId}/release")
    public ConversationDTOs.ConversationSummary release(
            @AuthenticationPrincipal AuthenticatedSeller authenticatedSeller,
            @PathVariable UUID conversationId
    ) {
        return conversationService.release(requireSellerId(authenticatedSeller), conversationId);
    }

    @PostMapping("/{conversationId}/resolve")
    public ConversationDTOs.ConversationSummary resolve(
            @AuthenticationPrincipal AuthenticatedSeller authenticatedSeller,
            @PathVariable UUID conversationId
    ) {
        return conversationService.resolve(requireSellerId(authenticatedSeller), conversationId);
    }

    @org.springframework.web.bind.annotation.DeleteMapping("/{conversationId}")
    @org.springframework.web.bind.annotation.ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(
            @AuthenticationPrincipal AuthenticatedSeller authenticatedSeller,
            @PathVariable UUID conversationId
    ) {
        conversationService.deleteConversation(requireSellerId(authenticatedSeller), conversationId);
    }

    private static UUID requireSellerId(AuthenticatedSeller authenticatedSeller) {
        if (authenticatedSeller == null || authenticatedSeller.sellerId() == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authenticated seller is required.");
        }
        return authenticatedSeller.sellerId();
    }
}
