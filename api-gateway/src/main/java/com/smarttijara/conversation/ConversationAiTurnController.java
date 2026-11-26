package com.smarttijara.conversation;

import com.smarttijara.notification.SellerNotificationDTOs.UrgentEscalationAlert;
import com.smarttijara.notification.SellerNotificationService;
import jakarta.validation.Valid;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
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
    private SellerNotificationService sellerNotifications;

    @Autowired(required = false)
    public void setSellerNotifications(SellerNotificationService sellerNotifications) {
        this.sellerNotifications = sellerNotifications;
    }

    @PostMapping("/admit")
    public ConversationAiTurnService.AdmissionResponse admit(
            @Valid @RequestBody ConversationAiTurnService.AdmissionRequest request) {
        return turns.admit(request);
    }

    @PostMapping("/claim-batch")
    public ConversationAiTurnService.BatchClaimResponse claimBatch(
            @Valid @RequestBody ConversationAiTurnService.BatchClaimRequest request) {
        var response = turns.claimBatch(request);
        if ("CLASSIFICATION_REQUIRES_ATTENTION".equals(response.reason())) {
            notifyInstagramEscalation(request.sellerId(), response.conversation(), "TAKEOVER", null);
        }
        return response;
    }

    @PostMapping("/claim")
    public ConversationAiTurnService.ClaimResponse claim(
            @Valid @RequestBody ConversationAiTurnService.ClaimRequest request) {
        var response = turns.claim(request);
        if ("CLASSIFICATION_REQUIRES_ATTENTION".equals(response.reason())) {
            notifyInstagramEscalation(request.sellerId(), response.conversation(), "TAKEOVER", null);
        }
        return response;
    }

    @PostMapping("/fail")
    public ResponseEntity<Void> fail(@Valid @RequestBody ConversationAiTurnService.FailRequest request) {
        turns.fail(request);
        String motif = request.reason() == ConversationAiTurnService.FailureReason.AI_HANDOFF
                ? "TAKEOVER" : "TECHNICAL_ERROR";
        notifyInstagramEscalation(
                request.sellerId(), request.conversationId(), motif, request.reason().name());
        return ResponseEntity.ok().build();
    }

    private void notifyInstagramEscalation(
            UUID sellerId, ConversationDTOs.ConversationSummary summary, String motif, String reason) {
        if (sellerNotifications == null || summary == null) {
            return;
        }
        sellerNotifications.recordUrgentEscalation(new UrgentEscalationAlert(
                sellerId, summary.id(), summary.customerName(), summary.customerPhone(),
                "INSTAGRAM", motif, reason));
    }

    private void notifyInstagramEscalation(
            UUID sellerId, UUID conversationId, String motif, String reason) {
        if (sellerNotifications == null || conversationId == null) {
            return;
        }
        sellerNotifications.recordUrgentEscalation(new UrgentEscalationAlert(
                sellerId, conversationId, null, null, "INSTAGRAM", motif, reason));
    }

    @PostMapping("/complete")
    public ResponseEntity<Void> complete(@Valid @RequestBody ConversationAiTurnService.CompleteRequest request) {
        turns.complete(request);
        return ResponseEntity.ok().build();
    }
}
