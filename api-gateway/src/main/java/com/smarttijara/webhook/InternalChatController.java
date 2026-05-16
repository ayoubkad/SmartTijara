package com.smarttijara.webhook;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Slf4j
@RestController
@RequestMapping("/api/internal/chat")
@RequiredArgsConstructor
public class InternalChatController {

    private final EvolutionApiService evolutionApiService;
    private final ObjectMapper objectMapper;

    public record SendReplyRequest(UUID sellerId, String phone, String agentReply) {}

    public record GetMediaRequest(UUID sellerId, String messageJson) {}

    public record GetMediaResponse(String base64, String mimetype) {}

    @PostMapping("/send-reply")
    public ResponseEntity<Void> sendReply(@RequestBody SendReplyRequest request) {
        log.info("📩 Internal request to send reply: sellerId={}, phone={}", request.sellerId(), request.phone());
        String remoteJid = request.phone().contains("@") ? request.phone() : request.phone() + "@s.whatsapp.net";
        evolutionApiService.sendTextMessage(request.sellerId(), remoteJid, request.agentReply());
        return ResponseEntity.ok().build();
    }

    @PostMapping("/get-media")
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
            log.warn("Invalid messageJson for sellerId={}: {}", request.sellerId(), e.getMessage());
            return ResponseEntity.badRequest().build();
        }
        EvolutionApiService.GetMediaResponse evoResp = evolutionApiService.getBase64FromMediaMessage(
                request.sellerId(), messageNode);
        return ResponseEntity.ok(new GetMediaResponse(evoResp.base64(), evoResp.mimetype()));
    }
}
