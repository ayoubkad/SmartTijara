package com.smarttijara.webhook;

import com.fasterxml.jackson.databind.JsonNode;
import com.smarttijara.auth.EvolutionInstanceWebhookConfigurer;
import com.smarttijara.auth.SellerPersistenceService;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/** Handles Evolution connection updates, QR rotations, expiration, and async onboarding activation retries. */
@Component
@RequiredArgsConstructor
@Slf4j
class WhatsAppConnectionEventHandler {
    /** Covers several Evolution QR rotations (~20s each) before Redis expiry. */
    private static final Duration WHATSAPP_QRCODE_TTL = Duration.ofSeconds(60);
    private static final String WHATSAPP_QRCODE_KEY_PREFIX = "smarttijara:wa:qr:";
    private static final int ACTIVATION_MAX_RETRIES = 5;
    private static final long ACTIVATION_INITIAL_DELAY_MS = 500;
    private static final double ACTIVATION_BACKOFF_MULTIPLIER = 2.0;
    private static final long ACTIVATION_MAX_DELAY_MS = 3000;
    private static final AtomicInteger ACTIVATION_RETRY_COUNTER = new AtomicInteger();

    record WebhookEventContext(UUID sellerId, JsonNode payloadNode, String instanceName) {}

    private record QrPayload(UUID sellerId, String base64Image) {}

    private final SellerPersistenceService sellerPersistenceService;
    private final WhatsAppRedisStatePublisher whatsAppRedisStatePublisher;
    private final EvolutionInstanceWebhookConfigurer evolutionInstanceWebhookConfigurer;
    private final WhatsAppOnboardingSupport onboardingSupport;

    private final ScheduledExecutorService activationRetryExecutor = Executors.newScheduledThreadPool(
            2,
            runnable -> {
                Thread thread = new Thread(runnable,
                        "activation-retry-" + ACTIVATION_RETRY_COUNTER.incrementAndGet());
                thread.setDaemon(true);
                return thread;
            }
    );

    @PreDestroy
    void shutdownActivationRetryExecutor() {
        activationRetryExecutor.shutdown();
    }

    void handleConnectionUpdate(WebhookEventContext event) {
        if (EvolutionWebhookParser.isWhatsappConnection(event.payloadNode())) {
            markWhatsappConnected(event);
            return;
        }
        if (!EvolutionWebhookParser.isWhatsappDisconnection(event.payloadNode())) {
            log.debug("connection.update without disconnection signal sellerId={}", event.sellerId());
            return;
        }
        markWhatsappDisconnected(event);
    }

    boolean handlePolymorphicMessageNode(WebhookEventContext event) {
        JsonNode messageNode = event.payloadNode();
        if (EvolutionWebhookParser.isMissing(messageNode) || !messageNode.isTextual()) {
            return false;
        }
        String alertText = messageNode.asText();
        log.warn("Evolution API instance alert payload received sellerId={} message={}",
                event.sellerId(), EvolutionWebhookParser.logSafe(alertText));
        if (EvolutionWebhookParser.isTerminalSessionAlert(alertText)) {
            markWhatsappDisconnected(event);
        }
        return true;
    }

    void handleQrCodeUpdated(WebhookEventContext event) {
        if (!canProcessQrEvent(event)) {
            return;
        }
        JsonNode dataNode = event.payloadNode().path("data");
        if (isQrAlertOrErrorPayload(event, dataNode)) {
            return;
        }
        String qrCodeBase64 = WhatsAppQrCodeCodec.extractQrCodeImageBase64(event.payloadNode());
        if (!StringUtils.hasText(qrCodeBase64)) {
            log.warn("qrcode.updated missing usable QR payload sellerId={}", event.sellerId());
            return;
        }
        persistQrAndTriggerFallbackAlert(new QrPayload(event.sellerId(), qrCodeBase64.trim()));
    }

    private boolean canProcessQrEvent(WebhookEventContext event) {
        if (sellerPersistenceService.isManuallyDisconnected(event.sellerId())) {
            log.debug("Ignoring delayed QR event after manual disconnect sellerId={}", event.sellerId());
            return false;
        }
        if (whatsAppRedisStatePublisher.isReady(event.sellerId())) {
            log.info("Ignoring qrcode.updated because WhatsApp is already connected sellerId={}", event.sellerId());
            synchronizeWebhook(event, false);
            return false;
        }
        if (EvolutionWebhookParser.isMissing(event.payloadNode())) {
            log.warn("qrcode.updated received without raw payload sellerId={}", event.sellerId());
            return false;
        }
        return true;
    }

    private boolean isQrAlertOrErrorPayload(WebhookEventContext event, JsonNode dataNode) {
        if (EvolutionWebhookParser.isQrCodeExpirationEvent(event.payloadNode(), dataNode)) {
            sellerPersistenceService.markOnboardingExpired(event.sellerId());
            log.info("Evolution reported an expired WhatsApp QR code sellerId={}", event.sellerId());
            return true;
        }
        JsonNode messageNode = dataNode.path("message");
        if (!EvolutionWebhookParser.isMissing(messageNode)
                && handlePolymorphicMessageNode(new WebhookEventContext(event.sellerId(), messageNode, event.instanceName()))) {
            return true;
        }
        if (dataNode.has("statusCode") && dataNode.get("statusCode").asInt() >= 400) {
            log.warn("Evolution API returned error payload for qrcode.updated event sellerId={} statusCode={} message={}",
                    event.sellerId(), dataNode.get("statusCode").asInt(), dataNode.path("message").asText("Unknown error"));
            return true;
        }
        return false;
    }

    private void persistQrAndTriggerFallbackAlert(QrPayload qrPayload) {
        try {
            if (!sellerPersistenceService.markOnboardingQrReady(
                    qrPayload.sellerId(), qrPayload.base64Image(), WHATSAPP_QRCODE_TTL)) {
                log.info("Ignoring qrcode.updated because WhatsApp is already connected sellerId={}", qrPayload.sellerId());
                return;
            }
            log.info("WhatsApp QR code stored sellerId={} key={} ttlSeconds={}",
                    qrPayload.sellerId(), WHATSAPP_QRCODE_KEY_PREFIX + qrPayload.sellerId(), WHATSAPP_QRCODE_TTL.toSeconds());
        } catch (Exception exception) {
            log.warn("Failed to store WhatsApp QR code sellerId={} error={}",
                    qrPayload.sellerId(), EvolutionWebhookParser.logSafe(exception.getMessage()));
            return;
        }
        onboardingSupport.triggerFallbackSmsIfNeeded(qrPayload.sellerId());
    }

    private void markWhatsappConnected(WebhookEventContext event) {
        try {
            if (sellerPersistenceService.isManuallyDisconnected(event.sellerId())) {
                log.debug("Ignoring delayed connection event after manual disconnect sellerId={}", event.sellerId());
                return;
            }
            if (sellerPersistenceService.activateSellerOnboarding(event.sellerId(), event.instanceName())) {
                completeConnectedOnboarding(event);
                return;
            }
            log.info("Webhook arrived before DB commit; scheduling async activation retry sellerId={}", event.sellerId());
            scheduleActivationRetry(event, 0);
        } catch (Exception exception) {
            log.warn("Failed to mark WhatsApp connected sellerId={} error={}",
                    event.sellerId(), EvolutionWebhookParser.logSafe(exception.getMessage()));
        }
    }

    private void completeConnectedOnboarding(WebhookEventContext event) {
        // Set Redis status to READY so resolve_whatsapp_status() reads READY immediately.
        whatsAppRedisStatePublisher.markConnected(event.sellerId());
        log.info("WhatsApp connected successfully sellerId={}", event.sellerId());
        synchronizeWebhook(event, false);
    }

    private void scheduleActivationRetry(WebhookEventContext event, int attemptIndex) {
        if (attemptIndex >= ACTIVATION_MAX_RETRIES) {
            log.warn("Exhausted all activation retries ({}) — seller still not visible sellerId={}",
                    ACTIVATION_MAX_RETRIES, event.sellerId());
            return;
        }
        long delayMs = computeRetryDelayWithJitter(attemptIndex);
        activationRetryExecutor.schedule(
                () -> executeActivationRetry(event, attemptIndex),
                delayMs,
                TimeUnit.MILLISECONDS);
    }

    private static long computeRetryDelayWithJitter(int attemptIndex) {
        long baseDelay = (long) (ACTIVATION_INITIAL_DELAY_MS * Math.pow(ACTIVATION_BACKOFF_MULTIPLIER, attemptIndex));
        long maxDelay = Math.min(baseDelay, ACTIVATION_MAX_DELAY_MS);
        long jitterRange = maxDelay / 10;
        long jitter = jitterRange > 0 ? ThreadLocalRandom.current().nextLong(-jitterRange, jitterRange) : 0;
        return maxDelay + jitter;
    }

    private void executeActivationRetry(WebhookEventContext event, int attemptIndex) {
        try {
            if (sellerPersistenceService.isManuallyDisconnected(event.sellerId())) {
                return;
            }
            if (sellerPersistenceService.activateSellerOnboarding(event.sellerId(), event.instanceName())) {
                whatsAppRedisStatePublisher.markConnected(event.sellerId());
                log.info("Async activation retry succeeded sellerId={} attempt={}", event.sellerId(), attemptIndex + 1);
                synchronizeWebhook(event, false);
                return;
            }
            log.info("Async activation retry: seller still not visible sellerId={} attempt={}",
                    event.sellerId(), attemptIndex + 1);
            scheduleActivationRetry(event, attemptIndex + 1);
        } catch (Exception ex) {
            log.warn("Async activation retry error sellerId={} attempt={} error={}",
                    event.sellerId(), attemptIndex + 1, EvolutionWebhookParser.logSafe(ex.getMessage()));
            scheduleActivationRetry(event, attemptIndex + 1);
        }
    }

    private void markWhatsappDisconnected(WebhookEventContext event) {
        try {
            if (sellerPersistenceService.isManuallyDisconnected(event.sellerId())) {
                return;
            }
            if (!sellerPersistenceService.markSellerDisconnected(event.sellerId())) {
                return;
            }
            log.info("WhatsApp connection lost unexpectedly sellerId={}", event.sellerId());
            synchronizeWebhook(event, true);
        } catch (Exception exception) {
            log.warn("Failed to mark WhatsApp disconnected sellerId={} error={}",
                    event.sellerId(), EvolutionWebhookParser.logSafe(exception.getMessage()));
        }
    }

    private void synchronizeWebhook(WebhookEventContext event, boolean disconnected) {
        String resolvedInstance = onboardingSupport.resolveInstanceNameSafe(event.sellerId(), event.instanceName());
        evolutionInstanceWebhookConfigurer.synchronizeInstanceWebhookAsync(
                resolvedInstance, event.sellerId(), disconnected);
    }
}
