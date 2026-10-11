package com.smarttijara.conversation;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/internal/conversations/ai-turn")
@RequiredArgsConstructor
public class ConversationAiTurnController {
    private final ConversationAiTurnService turns;

    @PostMapping("/admit")
    public ConversationAiTurnService.AdmissionResponse admit(
            @Valid @RequestBody ConversationAiTurnService.AdmissionRequest request) {
        return turns.admit(request);
    }

    @PostMapping("/claim-batch")
    public ConversationAiTurnService.BatchClaimResponse claimBatch(
            @Valid @RequestBody ConversationAiTurnService.BatchClaimRequest request) {
        return turns.claimBatch(request);
    }

    @PostMapping("/claim")
    public ConversationAiTurnService.ClaimResponse claim(
            @Valid @RequestBody ConversationAiTurnService.ClaimRequest request) {
        return turns.claim(request);
    }

    @PostMapping("/fail")
    public ResponseEntity<Void> fail(@Valid @RequestBody ConversationAiTurnService.FailRequest request) {
        turns.fail(request);
        return ResponseEntity.ok().build();
    }

    @PostMapping("/complete")
    public ResponseEntity<Void> complete(@Valid @RequestBody ConversationAiTurnService.CompleteRequest request) {
        turns.complete(request);
        return ResponseEntity.ok().build();
    }
}
