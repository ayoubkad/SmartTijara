package com.smarttijara.conversation;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class ConversationInternalController {

    private final ConversationService conversationService;

    @PutMapping("/api/internal/conversations/upsert")
    public ConversationDTOs.ConversationSummary upsert(
            @Valid @RequestBody ConversationDTOs.ConversationUpsertRequest request
    ) {
        return conversationService.upsert(
                request.sellerId(),
                request.customerPhone(),
                request.customerName(),
                request.lastMessage(),
                request.lastMessageRole(),
                request.status(),
                request.priorityDelta(),
                request.recordHistory(),
                request.messageId(),
                request.createdAt()
        );
    }
}
