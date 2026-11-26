package com.smarttijara.webhook;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.auth.EvolutionInstanceWebhookConfigurer;
import com.smarttijara.auth.SellerPersistenceService;
import com.smarttijara.auth.SellerRepository;
import com.smarttijara.conversation.ConversationHistoryService;
import com.smarttijara.conversation.ConversationService;
import com.smarttijara.notification.SmsNotificationService;
import jakarta.annotation.PreDestroy;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

@Slf4j
@Service
public class MessageProcessingService {
    private final SellerRepository sellerRepository;
    private final EvolutionApiService evolutionApiService;
    private final WhatsAppConnectionEventHandler connectionEvents;
    private final WebhookInboundMessageProcessor inboundProcessor;
    private final Executor virtualThreadExecutor;

    @Autowired
    MessageProcessingService(
            SellerRepository sellerRepository,
            EvolutionApiService evolutionApiService,
            WhatsAppConnectionEventHandler connectionEvents,
            WebhookInboundMessageProcessor inboundProcessor,
            @Autowired(required = false) @Qualifier("virtualThreadExecutor") Executor virtualThreadExecutor) {
        this.sellerRepository = sellerRepository;
        this.evolutionApiService = evolutionApiService;
        this.connectionEvents = connectionEvents;
        this.inboundProcessor = inboundProcessor;
        this.virtualThreadExecutor = virtualThreadExecutor != null ? virtualThreadExecutor : Runnable::run;
    }

    /** Legacy 10-argument constructor retained for unit-test direct instantiation. */
    public MessageProcessingService(
            StringRedisTemplate redisTemplate,
            EvolutionApiService evolutionApiService,
            ConversationService conversationService,
            ConversationHistoryService conversationHistoryService,
            SellerRepository sellerRepository,
            SellerPersistenceService sellerPersistenceService,
            SmsNotificationService smsNotificationService,
            WhatsAppRedisStatePublisher whatsAppRedisStatePublisher,
            EvolutionInstanceWebhookConfigurer evolutionInstanceWebhookConfigurer,
            ObjectMapper objectMapper) {
        this(
                sellerRepository,
                evolutionApiService,
                buildConnectionHandler(
                        new WhatsAppOnboardingSupport(redisTemplate, sellerRepository, smsNotificationService),
                        sellerPersistenceService, whatsAppRedisStatePublisher, evolutionInstanceWebhookConfigurer),
                new WebhookInboundMessageProcessor(
                        conversationService, conversationHistoryService,
                        new WhatsAppOnboardingSupport(redisTemplate, sellerRepository, smsNotificationService), objectMapper),
                null);
    }

    private static WhatsAppConnectionEventHandler buildConnectionHandler(
            WhatsAppOnboardingSupport support,
            SellerPersistenceService sellerPersistenceService,
            WhatsAppRedisStatePublisher whatsAppRedisStatePublisher,
            EvolutionInstanceWebhookConfigurer evolutionInstanceWebhookConfigurer) {
        return new WhatsAppConnectionEventHandler(
                sellerPersistenceService, whatsAppRedisStatePublisher, evolutionInstanceWebhookConfigurer, support);
    }

    @PreDestroy
    void shutdownActivationRetryExecutor() {
        connectionEvents.shutdownActivationRetryExecutor();
    }

    @Async("webhookExecutor")
    public void processIncomingMessage(UUID sellerId, EvolutionWebhookPayload payload) {
        processIncomingMessage(sellerId, payload, null);
    }

    @Async("webhookExecutor")
    public void processIncomingMessage(UUID sellerId, EvolutionWebhookPayload payload, JsonNode rawWebhookNode) {
        processIncomingMessage(sellerId, payload, rawWebhookNode, null);
    }

    @Async("webhookExecutor")
    public void processIncomingMessage(
            UUID sellerId, EvolutionWebhookPayload payload, JsonNode rawWebhookNode, Instant sourceReceivedAt) {
        markMessageTiming("handler_started_at", sellerId, payload, System.currentTimeMillis());
        MDC.put("sellerId", sellerId != null ? sellerId.toString() : "unknown");
        try {
            if (!validateWebhookTarget(sellerId, payload)) {
                return;
            }
            routeWebhookEvent(sellerId, payload, rawWebhookNode, sourceReceivedAt);
        } finally {
            MDC.remove("sellerId");
        }
    }

    private boolean validateWebhookTarget(UUID sellerId, EvolutionWebhookPayload payload) {
        if (sellerId == null) {
            log.warn("🔍 DEBUG WEBHOOK: Ignoring webhook with null sellerId");
            return false;
        }
        if (!sellerRepository.existsById(sellerId)) {
            log.warn("⚠️ [Ghost Instance Detected] Received webhook for non-existent sellerId={}. Initiating background purge on Evolution API...", sellerId);
            triggerGhostInstanceCleanup(resolveGhostInstanceName(sellerId, payload));
            return false;
        }
        if (payload == null) {
            log.warn("🔍 DEBUG WEBHOOK: Ignoring null payload for sellerId={}", sellerId);
            return false;
        }
        return true;
    }

    private void routeWebhookEvent(
            UUID sellerId, EvolutionWebhookPayload payload, JsonNode rawWebhookNode, Instant sourceReceivedAt) {
        String event = payload.event();
        var eventContext = new WhatsAppConnectionEventHandler.WebhookEventContext(
                sellerId, rawWebhookNode, payload.instance());
        if ("qrcode.updated".equalsIgnoreCase(event)) {
            connectionEvents.handleQrCodeUpdated(eventContext);
            return;
        }
        if ("connection.update".equalsIgnoreCase(event)) {
            connectionEvents.handleConnectionUpdate(eventContext);
            return;
        }
        if (!"messages.upsert".equalsIgnoreCase(event)) {
            log.info("🔍 DEBUG WEBHOOK: Received unhandled event sellerId={} event={}",
                    sellerId, EvolutionWebhookParser.logSafe(event));
            return;
        }
        if (isPolymorphicAlertPayload(sellerId, payload)) {
            return;
        }
        inboundProcessor.processMessagesUpsert(new WebhookInboundMessageProcessor.InboundBatch(
                sellerId, payload, rawWebhookNode, sourceReceivedAt));
    }

    private boolean isPolymorphicAlertPayload(UUID sellerId, EvolutionWebhookPayload payload) {
        if (payload.data() == null || payload.data().message() == null) {
            return false;
        }
        return connectionEvents.handlePolymorphicMessageNode(
                new WhatsAppConnectionEventHandler.WebhookEventContext(
                        sellerId, payload.data().message(), payload.instance()));
    }

    static void markMessageTiming(String stage, UUID sellerId, EvolutionWebhookPayload payload, long epochMillis) {
        EvolutionWebhookParser.markMessageTiming(stage, sellerId, payload, epochMillis);
    }

    static Instant sourceOccurredAt(JsonNode rawMessage) {
        return EvolutionWebhookParser.sourceOccurredAt(rawMessage);
    }

    private static String resolveGhostInstanceName(UUID sellerId, EvolutionWebhookPayload payload) {
        if (payload != null && StringUtils.hasText(payload.instance())) {
            return payload.instance().trim();
        }
        return "smarttijara-" + sellerId;
    }

    private void triggerGhostInstanceCleanup(String instanceName) {
        if (!StringUtils.hasText(instanceName)) {
            return;
        }
        if (virtualThreadExecutor != null) {
            CompletableFuture.runAsync(() -> evolutionApiService.deleteInstance(instanceName), virtualThreadExecutor);
        } else {
            CompletableFuture.runAsync(() -> evolutionApiService.deleteInstance(instanceName));
        }
    }
}
