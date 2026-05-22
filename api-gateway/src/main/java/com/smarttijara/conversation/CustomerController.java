package com.smarttijara.conversation;

import com.smarttijara.security.AuthenticatedSeller;
import jakarta.validation.Valid;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/customers")
@RequiredArgsConstructor
public class CustomerController {

    private final ConversationService conversationService;

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ConversationDTOs.ConversationSummary create(
            @AuthenticationPrincipal AuthenticatedSeller authenticatedSeller,
            @Valid @RequestBody ConversationDTOs.CreateCustomerRequest request
    ) {
        UUID sellerId = requireSellerId(authenticatedSeller);
        return conversationService.createCustomer(sellerId, request.name(), request.phone());
    }

    @GetMapping
    public Page<ConversationDTOs.ConversationSummary> list(
            @AuthenticationPrincipal AuthenticatedSeller authenticatedSeller,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        UUID sellerId = requireSellerId(authenticatedSeller);
        return conversationService.listCustomers(sellerId, page, size);
    }

    @GetMapping("/{id}")
    public ConversationDTOs.ConversationSummary get(
            @AuthenticationPrincipal AuthenticatedSeller authenticatedSeller,
            @PathVariable UUID id
    ) {
        UUID sellerId = requireSellerId(authenticatedSeller);
        return conversationService.getCustomer(sellerId, id);
    }

    @PatchMapping("/{id}")
    public ConversationDTOs.ConversationSummary update(
            @AuthenticationPrincipal AuthenticatedSeller authenticatedSeller,
            @PathVariable UUID id,
            @Valid @RequestBody ConversationDTOs.UpdateCustomerRequest request
    ) {
        UUID sellerId = requireSellerId(authenticatedSeller);
        return conversationService.updateCustomer(sellerId, id, request.name(), request.phone());
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(
            @AuthenticationPrincipal AuthenticatedSeller authenticatedSeller,
            @PathVariable UUID id
    ) {
        UUID sellerId = requireSellerId(authenticatedSeller);
        conversationService.deleteCustomer(sellerId, id);
    }

    private static UUID requireSellerId(AuthenticatedSeller authenticatedSeller) {
        if (authenticatedSeller == null || authenticatedSeller.sellerId() == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authenticated seller is required.");
        }
        return authenticatedSeller.sellerId();
    }
}
