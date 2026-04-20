package com.smarttijara.webhook;

import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

@Slf4j
@Service
@RequiredArgsConstructor
public class MessageProcessingService {

    @Async
    public void processIncomingMessage(UUID sellerId, EvolutionWebhookPayload payload) {
        MDC.put("sellerId", sellerId.toString());
        try {
            if (payload == null || !"messages.upsert".equals(payload.event())) {
                String event = payload == null ? null : payload.event();
                log.debug("Ignoring unsupported webhook event sellerId={} event={}", sellerId, event);
                return;
            }

            List<EvolutionWebhookPayload.WebhookMessage> messages = payload.data() != null
                    && payload.data().messages() != null
                    ? payload.data().messages()
                    : List.of();

            for (EvolutionWebhookPayload.WebhookMessage webhookMessage : messages) {
                if (webhookMessage == null || webhookMessage.key() == null) {
                    continue;
                }

                if (Boolean.TRUE.equals(webhookMessage.key().fromMe())) {
                    continue;
                }

                String remoteJid = webhookMessage.key().remoteJid();
                if (!StringUtils.hasText(remoteJid) || remoteJid.contains("@g.us")) {
                    continue;
                }

                String senderPhone = extractSenderPhone(remoteJid);
                String messageText = extractMessageText(webhookMessage.message());
                if (!StringUtils.hasText(senderPhone) || !StringUtils.hasText(messageText)) {
                    continue;
                }

                log.info(
                        "incoming_whatsapp_message sellerId={} senderPhone={} messageText={}",
                        sellerId,
                        senderPhone,
                        messageText
                );
            }
        } finally {
            MDC.remove("sellerId");
        }
    }

    private static String extractSenderPhone(String remoteJid) {
        int atIndex = remoteJid.indexOf('@');
        return atIndex > 0 ? remoteJid.substring(0, atIndex) : remoteJid;
    }

    private static String extractMessageText(EvolutionWebhookPayload.MessageContent messageContent) {
        if (messageContent == null) {
            return null;
        }

        if (StringUtils.hasText(messageContent.conversation())) {
            return messageContent.conversation().trim();
        }

        if (messageContent.extendedTextMessage() instanceof EvolutionWebhookPayload.ExtendedTextMessage extendedTextMessage
                && StringUtils.hasText(extendedTextMessage.text())) {
            return extendedTextMessage.text().trim();
        }

        return null;
    }
}
