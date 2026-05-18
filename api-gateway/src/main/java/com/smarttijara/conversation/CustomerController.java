package com.smarttijara.conversation;

import com.smarttijara.security.AuthenticatedSeller;
import jakarta.validation.Valid;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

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

    private static UUID requireSellerId(AuthenticatedSeller authenticatedSeller) {
        if (authenticatedSeller == null || authenticatedSeller.sellerId() == null) {
            throw new IllegalArgumentException("Authenticated seller is required.");
        }
        return authenticatedSeller.sellerId();
    }
}
