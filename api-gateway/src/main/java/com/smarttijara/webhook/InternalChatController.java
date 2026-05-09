package com.smarttijara.webhook;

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

    public record SendReplyRequest(UUID sellerId, String phone, String agentReply) {}

    @PostMapping("/send-reply")
    public ResponseEntity<Void> sendReply(@RequestBody SendReplyRequest request) {
        log.info("📩 Internal request to send reply: sellerId={}, phone={}", request.sellerId(), request.phone());
        String remoteJid = request.phone().contains("@") ? request.phone() : request.phone() + "@s.whatsapp.net";
        evolutionApiService.sendTextMessage(request.sellerId(), remoteJid, request.agentReply());
        return ResponseEntity.ok().build();
    }
}
