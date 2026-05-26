package com.smarttijara.webhook;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.auth.PromptResponse;
import com.smarttijara.auth.SellerService;
import com.smarttijara.common.LogSanitizer;
import com.smarttijara.conversation.ConversationService;
import java.time.Instant;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@Slf4j
@RestController
@RequiredArgsConstructor
public class InternalChatController {

    private final EvolutionApiService evolutionApiService;
    private final ObjectMapper objectMapper;
    private final SellerService sellerService;
    private final ConversationService conversationService;

    public record SendReplyRequest(UUID sellerId, String phone, String agentReply) {}

    public record GetMediaRequest(UUID sellerId, String messageJson) {}

    public record GetMediaResponse(String base64, String mimetype) {}

    public record LogMessageRequest(
            UUID sellerId,
            String phone,
            String role,
            String content,
            String messageId,
            Instant createdAt
    ) {}

    @PostMapping("/api/internal/chat/send-reply")
    public ResponseEntity<Void> sendReply(@RequestBody SendReplyRequest request) {
        log.info("📩 Internal request to send reply: sellerId={}, phone={}", request.sellerId(), LogSanitizer.sanitize(request.phone()));
        String remoteJid = request.phone().contains("@") ? request.phone() : request.phone() + "@s.whatsapp.net";
        evolutionApiService.sendTextMessage(request.sellerId(), remoteJid, request.agentReply());
        conversationService.recordAiReply(request.sellerId(), request.phone(), request.agentReply());
        return ResponseEntity.ok().build();
    }

    @PostMapping("/api/internal/chat/log-message")
    public ResponseEntity<Void> logMessage(@RequestBody LogMessageRequest request) {
        log.info("📩 Internal request to log message: sellerId={}, phone={}, role={}",
                request.sellerId(), LogSanitizer.sanitize(request.phone()), request.role());
        conversationService.appendHistory(
                request.sellerId(),
                request.phone(),
                request.role(),
                request.content(),
                request.messageId(),
                request.createdAt()
        );
        return ResponseEntity.ok().build();
    }

    @PostMapping("/api/internal/chat/get-media")
    public ResponseEntity<GetMediaResponse> getMedia(@RequestBody GetMediaRequest request) {
        log.info("📥 Internal request to download media: sellerId={}", request.sellerId());
        if (request.messageJson() == null || request.messageJson().isBlank()) {
            log.warn("Missing messageJson in get-media request for sellerId={}", request.sellerId());
            return ResponseEntity.badRequest().build();
        }
        JsonNode messageNode;
        try {
            messageNode = objectMapper.readTree(request.messageJson());
        } catch (JsonProcessingException e) {
            log.warn("Invalid messageJson for sellerId={}: {}", request.sellerId(), LogSanitizer.sanitize(e.getMessage()));
            return ResponseEntity.badRequest().build();
        }
        EvolutionApiService.GetMediaResponse evoResp = evolutionApiService.getBase64FromMediaMessage(
                request.sellerId(), messageNode);
        return ResponseEntity.ok(new GetMediaResponse(evoResp.base64(), evoResp.mimetype()));
    }

    @GetMapping("/api/internal/seller/{sellerId}/prompt")
    public PromptResponse getSellerPrompt(@PathVariable UUID sellerId) {
        return new PromptResponse(sellerService.getCustomPrompt(sellerId));
    }
}
