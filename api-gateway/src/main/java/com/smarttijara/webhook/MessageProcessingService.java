package com.smarttijara.webhook;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.WriterException;
import com.google.zxing.client.j2se.MatrixToImageWriter;
import com.google.zxing.qrcode.QRCodeWriter;
import com.smarttijara.auth.EvolutionInstanceWebhookConfigurer;
import com.smarttijara.auth.Seller;
import com.smarttijara.auth.SellerPersistenceService;
import com.smarttijara.auth.SellerRepository;
import com.smarttijara.common.LogSanitizer;
import com.smarttijara.common.PhoneNormalizer;
import com.smarttijara.conversation.ConversationService;
import com.smarttijara.conversation.ConversationHistoryService;
import com.smarttijara.conversation.MessageClassifier;
import com.smarttijara.conversation.RealtimeDiagnostics;
import com.smarttijara.notification.SmsNotificationService;
import jakarta.annotation.PreDestroy;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

@Slf4j
@Service
public class MessageProcessingService {

    private static final Duration WEBHOOK_IDEMPOTENCE_TTL = Duration.ofHours(24);
    private static final Duration WEBHOOK_PROCESSING_TTL = Duration.ofMinutes(5);
    /** Covers several Evolution QR rotations (~20s each) before Redis expiry. */
    private static final Duration WHATSAPP_QRCODE_TTL = Duration.ofSeconds(60);
    private static final Duration WHATSAPP_QRCODE_ALERT_TTL = Duration.ofMinutes(30);
    private static final String SELLER_NAME_KEY_PREFIX = "smarttijara:seller:name:";
    private static final String DASHBOARD_OVERVIEW_CACHE_KEY_PREFIX = "smarttijara:dashboard:overview:v6:";
    private static final String WHATSAPP_STATUS_KEY_PREFIX = "smarttijara:wa:status:";
    private static final String WHATSAPP_SETTINGS_STATUS_CACHE_KEY_PREFIX = "smarttijara:whatsapp:status:";
    private static final String WHATSAPP_QRCODE_KEY_PREFIX = "smarttijara:wa:qr:";
    private static final String WHATSAPP_LEGACY_QRCODE_KEY_PREFIX = "smarttijara:whatsapp:qrcode:";
    private static final String WHATSAPP_QRCODE_ALERT_KEY_PREFIX = "smarttijara:whatsapp:qrcode:alerted:";
    private static final String WHATSAPP_INSTANCE_KEY_PREFIX = "smarttijara:wa:instance:";
    private static final int WHATSAPP_DISCONNECT_STATUS_REASON = 428;
    private static final int QR_IMAGE_SIZE = 320;
    private static final List<String> QRCODE_FIELDS = List.of(
            "base64", "image", "qrOrCode", "qrcode", "code", "pairingCode");
    private static final String DEFAULT_STORE_NAME = "المتجر";
    private static final String FALLBACK_SMS_MESSAGE =
            "Alerte SmartTijara : Votre assistant IA est en pause suite à une déconnexion WhatsApp. "
                    + "Rendez-vous sur votre tableau de bord pour scanner le nouveau QR code.";
    private static final RedisScript<Long> RELEASE_PROCESSING_LOCK_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('GET', KEYS[1]) == ARGV[1] then return redis.call('DEL', KEYS[1]) end return 0",
            Long.class
    );

    /**
     * Async non-blocking retry scheduler for webhook activation.
     * Uses daemon threads to avoid blocking JVM shutdown.
     * Max 5 retries with exponential backoff and jitter.
     */
    private static final int ACTIVATION_MAX_RETRIES = 5;
    private static final long ACTIVATION_INITIAL_DELAY_MS = 500;
    private static final double ACTIVATION_BACKOFF_MULTIPLIER = 2.0;
    private static final long ACTIVATION_MAX_DELAY_MS = 3000;
    private static final AtomicInteger ACTIVATION_RETRY_COUNTER = new AtomicInteger();

    private final StringRedisTemplate redisTemplate;
    private final EvolutionApiService evolutionApiService;
    private final ConversationService conversationService;
    private final ConversationHistoryService conversationHistoryService;
    private final SellerRepository sellerRepository;
    private final SellerPersistenceService sellerPersistenceService;
    private final SmsNotificationService smsNotificationService;
    private final WhatsAppRedisStatePublisher whatsAppRedisStatePublisher;
    private final EvolutionInstanceWebhookConfigurer evolutionInstanceWebhookConfigurer;
    private final ObjectMapper objectMapper;
    private final Executor virtualThreadExecutor;

    private final ScheduledExecutorService activationRetryExecutor = Executors.newScheduledThreadPool(
            2,
            runnable -> {
                Thread thread = new Thread(runnable,
                        "activation-retry-" + ACTIVATION_RETRY_COUNTER.incrementAndGet());
                thread.setDaemon(true);
                return thread;
            }
    );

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
            ObjectMapper objectMapper
    ) {
        this(redisTemplate, evolutionApiService, conversationService, conversationHistoryService, sellerRepository,
                sellerPersistenceService, smsNotificationService, whatsAppRedisStatePublisher,
                evolutionInstanceWebhookConfigurer, objectMapper, null);
    }

    @Autowired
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
            ObjectMapper objectMapper,
            @Autowired(required = false) @Qualifier("virtualThreadExecutor") Executor virtualThreadExecutor
    ) {
        this.redisTemplate = redisTemplate;
        this.evolutionApiService = evolutionApiService;
        this.conversationService = conversationService;
        this.conversationHistoryService = conversationHistoryService;
        this.sellerRepository = sellerRepository;
        this.sellerPersistenceService = sellerPersistenceService;
        this.smsNotificationService = smsNotificationService;
        this.whatsAppRedisStatePublisher = whatsAppRedisStatePublisher;
        this.evolutionInstanceWebhookConfigurer = evolutionInstanceWebhookConfigurer;
        this.objectMapper = objectMapper;
        this.virtualThreadExecutor = virtualThreadExecutor != null ? virtualThreadExecutor : Runnable::run;
    }

    @PreDestroy
    void shutdownActivationRetryExecutor() {
        activationRetryExecutor.shutdown();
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
    public void processIncomingMessage(UUID sellerId, EvolutionWebhookPayload payload, JsonNode rawWebhookNode,
            Instant sourceReceivedAt) {
        markMessageTiming("handler_started_at", sellerId, payload, System.currentTimeMillis());
        MDC.put("sellerId", sellerId != null ? sellerId.toString() : "unknown");
        try {
            if (sellerId == null) {
                log.warn("🔍 DEBUG WEBHOOK: Ignoring webhook with null sellerId");
                return;
            }

            if (!sellerRepository.existsById(sellerId)) {
                log.warn("⚠️ [Ghost Instance Detected] Received webhook for non-existent sellerId={}. Initiating background purge on Evolution API...", sellerId);
                String instanceName = resolveGhostInstanceName(sellerId, payload);
                triggerGhostInstanceCleanup(instanceName);
                return;
            }

            if (payload == null) {
                log.warn("🔍 DEBUG WEBHOOK: Ignoring null payload for sellerId={}", sellerId);
                return;
            }

            // Tâche 2 : Filtrer les logs inutiles - ne logger succinctement que les événements non traités
            if ("qrcode.updated".equalsIgnoreCase(payload.event())) {
                handleQrCodeUpdated(sellerId, rawWebhookNode, payload.instance());
                return;
            }
            if ("connection.update".equalsIgnoreCase(payload.event())) {
                handleConnectionUpdate(sellerId, rawWebhookNode, payload.instance());
                return;
            }
            if (!"messages.upsert".equalsIgnoreCase(payload.event())) {
                log.info("🔍 DEBUG WEBHOOK: Received unhandled event sellerId={} event={}",
                        sellerId, logSafe(payload.event()));
                return;
            }

            // Si c'est messages.upsert, on logge plus de détails mais sans l'apiKey (déjà géré par toString de payload)
            log.info("🔍 DEBUG WEBHOOK: Processing messages.upsert for sellerId={}", sellerId);

            if (payload.data() != null && payload.data().message() != null) {
                if (handlePolymorphicMessageNode(sellerId, payload.data().message(), payload.instance())) {
                    return;
                }
            }

            List<EvolutionWebhookPayload.WebhookMessage> messages;
            if (payload.data() != null && payload.data().messages() != null) {
                messages = payload.data().messages();
            } else if (payload.data() != null && payload.data().key() != null) {
                EvolutionWebhookPayload.MessageContent messageContent =
                        resolveMessageContent(payload.data().message());
                messages = List.of(new EvolutionWebhookPayload.WebhookMessage(
                        payload.data().key(),
                        null,
                        messageContent,
                        payload.data().status()
                ));
            } else {
                messages = List.of();
            }

            Map<String, JsonNode> rawWebhookMessagesById = buildRawWebhookMessagesById(rawWebhookNode);

            for (EvolutionWebhookPayload.WebhookMessage webhookMessage : messages) {
                if (webhookMessage == null || webhookMessage.key() == null) {
                    continue;
                }

                String messageId = webhookMessage.key().id();
                String remoteJid = webhookMessage.key().remoteJid();
                boolean fromMe = Boolean.TRUE.equals(webhookMessage.key().fromMe());

                if (!StringUtils.hasText(remoteJid) || remoteJid.contains("@g.us")) {
                    log.debug("🔍 DEBUG WEBHOOK: Skipping invalid or group message remoteJid={} messageId={}",
                            logSafe(remoteJid), logSafe(messageId));
                    continue;
                }

                String senderPhone = extractSenderPhone(remoteJid);
                String maskedPhone = maskPhone(senderPhone);

                // Tâche 3 : Masquage des données sensibles dans les logs
                log.info("🔍 DEBUG WEBHOOK: Processing messageId={} from={}", logSafe(messageId), logSafe(maskedPhone));

                String effectiveMessageId = StringUtils.hasText(messageId) ? messageId : UUID.randomUUID().toString();

                if (!fromMe && StringUtils.hasText(messageId)) {
                    String dedupKey = "smarttijara:dedup:msg:" + sellerId + ":" + messageId;
                    try {
                        Boolean isNewMessage = redisTemplate.opsForValue().setIfAbsent(dedupKey, "1", Duration.ofMinutes(10));
                        if (Boolean.FALSE.equals(isNewMessage)) {
                            log.debug("⏩ [Deduplication] Dropping duplicate WhatsApp message sellerId={}, messageId={}",
                                    sellerId, logSafe(messageId));
                            continue;
                        }
                    } catch (Exception e) {
                        log.warn("⚠️ [Deduplication Fail-Open] Redis error during deduplication check for sellerId={}, messageId={}: {}. Proceeding with processing.",
                                sellerId, logSafe(messageId), e.getMessage());
                    }
                }

                String webhookMessageScope = webhookMessageScope(sellerId, effectiveMessageId);
                String processedKey = "smarttijara:webhook:processed:" + webhookMessageScope;
                if (Boolean.TRUE.equals(redisTemplate.hasKey(processedKey))) {
                    log.debug("🔍 DEBUG WEBHOOK: Message already processed messageId={}", logSafe(effectiveMessageId));
                    continue;
                }

                String processingKey = "smarttijara:webhook:processing:" + webhookMessageScope;
                String processingToken = UUID.randomUUID().toString();

                try {
                    Boolean acquiredProcessingLock = redisTemplate
                            .opsForValue()
                            .setIfAbsent(processingKey, processingToken, WEBHOOK_PROCESSING_TTL);

                    if (!Boolean.TRUE.equals(acquiredProcessingLock)) {
                        continue;
                    }

                    try {
                        EvolutionWebhookPayload.MessageContent msgContent = webhookMessage.message();
                        JsonNode rawWebhookMessage = resolveRawWebhookMessage(effectiveMessageId, rawWebhookMessagesById);

                        if (fromMe) {
                            String merchantMessage = extractMessageText(msgContent);
                            if (!StringUtils.hasText(merchantMessage)) {
                                MediaMessageInfo merchantMedia = extractMediaMessage(msgContent, rawWebhookMessage);
                                if (merchantMedia != null) {
                                    merchantMessage = "image".equals(merchantMedia.messageType()) ? "Image message" : "Audio message";
                                }
                            }
                            if (!StringUtils.hasText(merchantMessage)) {
                                log.debug("🔍 DEBUG WEBHOOK: Skipping outgoing message without content messageId={}",
                                        logSafe(messageId));
                                continue;
                            }

                            conversationService.recordMerchantReply(sellerId, senderPhone, merchantMessage);
                            invalidateDashboardOverviewCache(sellerId);
                            redisTemplate.opsForValue().set(processedKey, "1", WEBHOOK_IDEMPOTENCE_TTL);
                            continue;
                        }

                        MediaMessageInfo media = extractMediaMessage(msgContent, rawWebhookMessage);

                        java.util.Map<String, String> streamData = new java.util.HashMap<>();
                        streamData.put("messageId", effectiveMessageId);
                        streamData.put("sellerId", sellerId.toString());
                        streamData.put("senderPhone", senderPhone);
                        streamData.put("remoteJid", remoteJid);
                        streamData.put("customerName", StringUtils.hasText(webhookMessage.pushName()) ? webhookMessage.pushName().trim() : "");

                        String messageTextForClassification;

                        if (media != null) {
                            streamData.put("messageType", media.messageType());
                            messageTextForClassification = media.messageType().equals("image") ? "Image message" : "Audio message";
                            streamData.put("lastMessage", messageTextForClassification);
                            if (StringUtils.hasText(media.mediaKey())) {
                                streamData.put("mediaKey", media.mediaKey());
                            }
                            streamData.put("messageJson", rawWebhookMessage != null ? rawWebhookMessage.toString() : "");
                            streamData.put("mimetype", defaultMimetypeIfBlank(media.messageType(), media.mimetype()));
                            if ("audio".equals(media.messageType())) {
                                streamData.put("seconds", media.seconds() != null ? media.seconds().toString() : "0");
                            }
                            log.debug("Publishing media message to chat:events type={} messageId={}",
                                    logSafe(media.messageType()), logSafe(effectiveMessageId));
                        } else {
                            String messageText = extractMessageText(msgContent);
                            if (!StringUtils.hasText(messageText)) {
                                log.debug("Skipping empty or unsupported message sellerId={} messageId={}",
                                        sellerId, logSafe(effectiveMessageId));
                                continue;
                            }
                            streamData.put("messageType", "text");
                            streamData.put("messageText", messageText);
                            streamData.put("lastMessage", messageText);
                            messageTextForClassification = messageText;
                            log.info("🔍 DEBUG WEBHOOK: Publishing text message to chat:events for messageId={} (text length={})",
                                    logSafe(effectiveMessageId), messageText.length());
                        }

                        boolean whatsappAiEnabled = isWhatsAppAiEnabled(sellerId);
                        String conversationStatus = whatsappAiEnabled
                                ? MessageClassifier.classify(messageTextForClassification)
                                : MessageClassifier.HUMAN_TAKEN;
                        streamData.put("conversationStatus", conversationStatus);
                        streamData.put("priorityDelta", String.valueOf(MessageClassifier.priorityDelta(conversationStatus)));

                        // Historical UI delivery must not wait for the AI worker's quiet window.
                        // Priority scoring remains in the existing worker batch (exactly once).
                        Instant sourceOccurredAt = sourceOccurredAt(rawWebhookMessage);
                        var inboundRouting = sourceReceivedAt != null
                                ? conversationHistoryService.recordIncomingMessage(sellerId, senderPhone,
                                        streamData.get("customerName"), messageTextForClassification,
                                        conversationStatus, effectiveMessageId, sourceOccurredAt, sourceReceivedAt)
                                : sourceOccurredAt == null
                                ? conversationHistoryService.recordIncomingMessage(sellerId, senderPhone,
                                        streamData.get("customerName"), messageTextForClassification,
                                        conversationStatus, effectiveMessageId)
                                : conversationHistoryService.recordIncomingMessage(sellerId, senderPhone,
                                        streamData.get("customerName"), messageTextForClassification,
                                        conversationStatus, effectiveMessageId, sourceOccurredAt);
                        streamData.put("conversationId", inboundRouting.conversationId().toString());
                        streamData.put("aiEpoch", Long.toString(inboundRouting.aiEpoch()));
                        if (whatsappAiEnabled) {
                            redisTemplate.opsForStream().add("chat:events", streamData);
                        } else {
                            log.info("event=WHATSAPP_AI_DISABLED_SKIPPED channel=WHATSAPP sellerId={} conversationId={}",
                                    sellerId, inboundRouting.conversationId());
                        }
                        invalidateDashboardOverviewCache(sellerId);

                        try {
                            conversationService.reopenIfResolved(
                                    sellerId,
                                    senderPhone,
                                    conversationStatus,
                                    messageTextForClassification,
                                    effectiveMessageId
                            );
                        } catch (Exception exception) {
                            log.error("Failed to reopen conversation if resolved sellerId={} phone={} error={}",
                                    sellerId, maskPhone(senderPhone), logSafe(exception.getMessage()));
                        }

                        redisTemplate.opsForValue().set(processedKey, "1", WEBHOOK_IDEMPOTENCE_TTL);
                    } finally {
                        releaseProcessingLock(processingKey, processingToken);
                    }
                } catch (Exception exception) {
                    log.error("🔍 DEBUG WEBHOOK: Exception during processing for messageId={} sellerId={} error={}",
                            logSafe(effectiveMessageId), sellerId, logSafe(exception.getMessage()));
                }
            }
        } finally {
            MDC.remove("sellerId");
        }
    }

    static void markMessageTiming(String stage, UUID sellerId, EvolutionWebhookPayload payload, long epochMillis) {
        if (!RealtimeDiagnostics.enabled() || payload == null || payload.data() == null
                || !"messages.upsert".equalsIgnoreCase(payload.event())) {
            return;
        }
        if (payload.data().messages() != null) {
            for (EvolutionWebhookPayload.WebhookMessage message : payload.data().messages()) {
                if (message != null && message.key() != null) {
                    RealtimeDiagnostics.mark(stage, sellerId, message.key().id(), epochMillis);
                }
            }
        } else if (payload.data().key() != null) {
            RealtimeDiagnostics.mark(stage, sellerId, payload.data().key().id(), epochMillis);
        }
    }

    private void invalidateDashboardOverviewCache(UUID sellerId) {
        try {
            redisTemplate.delete(DASHBOARD_OVERVIEW_CACHE_KEY_PREFIX + sellerId);
        } catch (Exception exception) {
            log.warn("Failed to invalidate dashboard overview cache sellerId={} error={}",
                    sellerId,
                    logSafe(exception.getMessage()));
        }
    }

    private void releaseProcessingLock(String processingKey, String processingToken) {
        try {
            redisTemplate.execute(RELEASE_PROCESSING_LOCK_SCRIPT, List.of(processingKey), processingToken);
        } catch (Exception exception) {
            log.warn("Failed to release webhook processing lease");
        }
    }

    /** Provider IDs are opaque and only unique within the seller's WhatsApp integration. */
    private static String webhookMessageScope(UUID sellerId, String messageId) {
        try {
            String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(messageId.getBytes(StandardCharsets.UTF_8)));
            return sellerId + ":WHATSAPP:" + digest;
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private void handleConnectionUpdate(UUID sellerId, JsonNode rawWebhookNode, String instanceName) {
        if (isWhatsappConnection(rawWebhookNode)) {
            markWhatsappConnected(sellerId, instanceName);
            return;
        }

        if (!isWhatsappDisconnection(rawWebhookNode)) {
            log.debug("connection.update without disconnection signal sellerId={}", sellerId);
            return;
        }

        markWhatsappDisconnected(sellerId, instanceName);
    }

    private void markWhatsappConnected(UUID sellerId, String instanceName) {
        try {
            if (sellerPersistenceService.isManuallyDisconnected(sellerId)) {
                log.debug("Ignoring delayed connection event after manual disconnect sellerId={}", sellerId);
                return;
            }
            boolean activated = sellerPersistenceService.activateSellerOnboarding(sellerId, instanceName);

            if (activated) {
                // Set Redis status to READY + clear onboarding artifacts + publish event.
                // Uses SET (not DELETE) so the AI service's resolve_whatsapp_status()
                // reads "READY" immediately rather than null → DISCONNECTED.
                whatsAppRedisStatePublisher.markConnected(sellerId);
                log.info("WhatsApp connected successfully sellerId={}", sellerId);

                // Dynamically reconfigure Evolution API webhook to drop QR code events now that connection is stable
                String resolvedInstance = resolveInstanceNameSafe(sellerId, instanceName);
                evolutionInstanceWebhookConfigurer.synchronizeInstanceWebhookAsync(resolvedInstance, sellerId, false);
            } else {
                // Seller row not yet committed (transaction race).
                // Schedule async non-blocking retry — does NOT hold any thread.
                log.info("Webhook arrived before DB commit; scheduling async activation retry sellerId={}", sellerId);
                scheduleActivationRetry(sellerId, instanceName, 0);
            }
        } catch (Exception exception) {
            log.warn("Failed to mark WhatsApp connected sellerId={} error={}",
                    sellerId,
                    logSafe(exception.getMessage()));
        }
    }

    /**
     * Schedules a non-blocking retry for seller activation using exponential backoff.
     * Delays: 200ms → 500ms → 1500ms. The webhook HTTP socket is already released.
     * Each retry opens a new short-lived @Transactional scope (no thread held between retries).
     */
    private void scheduleActivationRetry(UUID sellerId, String instanceName, int attemptIndex) {
        if (attemptIndex >= ACTIVATION_MAX_RETRIES) {
            log.warn("Exhausted all activation retries ({}) — seller still not visible sellerId={}",
                    ACTIVATION_MAX_RETRIES, sellerId);
            return;
        }

        long baseDelay = (long) (ACTIVATION_INITIAL_DELAY_MS * Math.pow(ACTIVATION_BACKOFF_MULTIPLIER, attemptIndex));
        long maxDelayWithJitter = Math.min(baseDelay, ACTIVATION_MAX_DELAY_MS);
        long jitterRange = maxDelayWithJitter / 10;
        long jitter = jitterRange > 0 ? java.util.concurrent.ThreadLocalRandom.current().nextLong(-jitterRange, jitterRange) : 0;
        long delayMs = maxDelayWithJitter + jitter;

        activationRetryExecutor.schedule(() -> {
            try {
                if (sellerPersistenceService.isManuallyDisconnected(sellerId)) {
                    return;
                }
                boolean activated = sellerPersistenceService.activateSellerOnboarding(sellerId, instanceName);
                if (activated) {
                    whatsAppRedisStatePublisher.markConnected(sellerId);
                    log.info("Async activation retry succeeded sellerId={} attempt={}", sellerId, attemptIndex + 1);
                    String resolvedInstance = resolveInstanceNameSafe(sellerId, instanceName);
                    evolutionInstanceWebhookConfigurer.synchronizeInstanceWebhookAsync(resolvedInstance, sellerId, false);
                } else {
                    log.info("Async activation retry: seller still not visible sellerId={} attempt={}",
                            sellerId, attemptIndex + 1);
                    scheduleActivationRetry(sellerId, instanceName, attemptIndex + 1);
                }
            } catch (Exception ex) {
                log.warn("Async activation retry error sellerId={} attempt={} error={}",
                        sellerId, attemptIndex + 1, logSafe(ex.getMessage()));
                scheduleActivationRetry(sellerId, instanceName, attemptIndex + 1);
            }
        }, delayMs, TimeUnit.MILLISECONDS);
    }

    private static boolean isWhatsappConnection(JsonNode rawWebhookNode) {
        if (rawWebhookNode == null || rawWebhookNode.isNull() || rawWebhookNode.isMissingNode()) {
            return false;
        }
        if (isConnectionNode(rawWebhookNode)) {
            return true;
        }
        return isConnectionNode(rawWebhookNode.path("data"));
    }

    private static boolean isConnectionNode(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return false;
        }

        // Check multiple fields for connection status, mirroring EvolutionOnboardingClient robustness
        for (String field : new String[] {"state", "connectionStatus", "connection_state", "status", "connection_status"}) {
            JsonNode valueNode = node.get(field);
            if (valueNode != null && valueNode.isTextual()) {
                String val = valueNode.asText().toLowerCase(java.util.Locale.ROOT);
                if ("open".equals(val) || "connected".equals(val)) {
                    return true;
                }
            }
        }

        JsonNode connectedNode = node.get("connected");
        return connectedNode != null && connectedNode.isBoolean() && connectedNode.asBoolean();
    }

    /**
     * Handles Evolution payloads where {@code data.message} is a plain string alert instead of a JSON object.
     *
     * @return {@code true} when the node was a textual alert and downstream processing must stop
     */
    private boolean handlePolymorphicMessageNode(UUID sellerId, JsonNode messageNode, String instanceName) {
        if (messageNode == null || messageNode.isNull() || messageNode.isMissingNode()) {
            return false;
        }
        if (!messageNode.isTextual()) {
            return false;
        }

        String alertText = messageNode.asText();
        log.warn("Evolution API instance alert payload received sellerId={} message={}",
                sellerId, logSafe(alertText));

        if (isTerminalSessionAlert(alertText)) {
            markWhatsappDisconnected(sellerId, instanceName);
        }
        return true;
    }

    private EvolutionWebhookPayload.MessageContent resolveMessageContent(JsonNode messageNode) {
        if (messageNode == null || messageNode.isNull() || messageNode.isMissingNode()) {
            return null;
        }
        if (messageNode.isTextual()) {
            return null;
        }
        if (!messageNode.isObject()) {
            log.warn("Unsupported Evolution message node type sellerId context type={}", messageNode.getNodeType());
            return null;
        }
        try {
            return objectMapper.treeToValue(messageNode, EvolutionWebhookPayload.MessageContent.class);
        } catch (Exception exception) {
            log.warn("Failed to map Evolution message object to MessageContent error={}",
                    logSafe(exception.getMessage()));
            return null;
        }
    }

    private static boolean isTerminalSessionAlert(String text) {
        if (!StringUtils.hasText(text)) {
            return false;
        }
        String normalized = text.toLowerCase(Locale.ROOT);
        return normalized.contains("limit reached") || normalized.contains("please login again");
    }

    private void markWhatsappDisconnected(UUID sellerId, String instanceName) {
        try {
            if (sellerPersistenceService.isManuallyDisconnected(sellerId)) {
                return;
            }
            if (!sellerPersistenceService.markSellerDisconnected(sellerId)) {
                return;
            }
            log.info("WhatsApp connection lost unexpectedly sellerId={}", sellerId);
            String resolvedInstance = resolveInstanceNameSafe(sellerId, instanceName);
            evolutionInstanceWebhookConfigurer.synchronizeInstanceWebhookAsync(resolvedInstance, sellerId, true);
        } catch (Exception exception) {
            log.warn("Failed to mark WhatsApp disconnected sellerId={} error={}",
                    sellerId,
                    logSafe(exception.getMessage()));
        }
    }

    private static boolean isWhatsappDisconnection(JsonNode rawWebhookNode) {
        if (rawWebhookNode == null || rawWebhookNode.isNull() || rawWebhookNode.isMissingNode()) {
            return false;
        }
        if (isDisconnectionNode(rawWebhookNode)) {
            return true;
        }
        return isDisconnectionNode(rawWebhookNode.path("data"));
    }

    private static boolean isDisconnectionNode(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return false;
        }

        JsonNode statusNode = node.get("status");
        if (statusNode != null && statusNode.isTextual()) {
            String status = statusNode.asText();
            if ("CLOSE".equalsIgnoreCase(status) || "closed".equalsIgnoreCase(status)) {
                return true;
            }
        }

        JsonNode stateNode = node.get("state");
        if (stateNode != null && stateNode.isTextual()) {
            String state = stateNode.asText();
            if ("close".equalsIgnoreCase(state) || "refused".equalsIgnoreCase(state)) {
                return true;
            }
        }

        if (isDisconnectStatusReason(node.get("statusReason"))) {
            return true;
        }

        JsonNode disconnectedNode = node.get("disconnected");
        if (disconnectedNode != null && disconnectedNode.isBoolean() && disconnectedNode.asBoolean()) {
            return true;
        }

        JsonNode subEventNode = node.get("subEvent");
        return subEventNode != null
                && subEventNode.isTextual()
                && "logout".equalsIgnoreCase(subEventNode.asText());
    }

    private static boolean isDisconnectStatusReason(JsonNode statusReasonNode) {
        if (statusReasonNode == null || statusReasonNode.isNull() || statusReasonNode.isMissingNode()) {
            return false;
        }
        if (statusReasonNode.isIntegralNumber()) {
            return statusReasonNode.asInt() == WHATSAPP_DISCONNECT_STATUS_REASON;
        }
        if (statusReasonNode.isTextual()) {
            try {
                return Integer.parseInt(statusReasonNode.asText().trim()) == WHATSAPP_DISCONNECT_STATUS_REASON;
            } catch (NumberFormatException ignored) {
                return false;
            }
        }
        return false;
    }

    private void handleQrCodeUpdated(UUID sellerId, JsonNode rawWebhookNode, String instanceName) {
        if (sellerPersistenceService.isManuallyDisconnected(sellerId)) {
            log.debug("Ignoring delayed QR event after manual disconnect sellerId={}", sellerId);
            return;
        }
        if (whatsAppRedisStatePublisher.isReady(sellerId)) {
            log.info("Ignoring qrcode.updated because WhatsApp is already connected sellerId={}", sellerId);
            String resolvedInstance = resolveInstanceNameSafe(sellerId, instanceName);
            evolutionInstanceWebhookConfigurer.synchronizeInstanceWebhookAsync(resolvedInstance, sellerId, false);
            return;
        }

        if (rawWebhookNode == null || rawWebhookNode.isNull() || rawWebhookNode.isMissingNode()) {
            log.warn("qrcode.updated received without raw payload sellerId={}", sellerId);
            return;
        }

        JsonNode dataNode = rawWebhookNode.path("data");

        if (isQrCodeExpirationEvent(rawWebhookNode, dataNode)) {
            sellerPersistenceService.markOnboardingExpired(sellerId);
            log.info("Evolution reported an expired WhatsApp QR code sellerId={}", sellerId);
            return;
        }

        JsonNode messageNode = dataNode.path("message");
        if (!messageNode.isMissingNode() && !messageNode.isNull()) {
            if (handlePolymorphicMessageNode(sellerId, messageNode, instanceName)) {
                return;
            }
        }

        if (dataNode.has("statusCode") && dataNode.get("statusCode").asInt() >= 400) {
            log.warn("Evolution API returned error payload for qrcode.updated event sellerId={} statusCode={} message={}",
                    sellerId,
                    dataNode.get("statusCode").asInt(),
                    dataNode.path("message").asText("Unknown error"));
            return;
        }

        String qrCodeBase64 = extractQrCodeImageBase64(rawWebhookNode);
        if (!StringUtils.hasText(qrCodeBase64)) {
            log.warn("qrcode.updated missing usable QR payload sellerId={}", sellerId);
            return;
        }

        try {
            if (!storeQrCodeUnlessConnected(sellerId, qrCodeBase64.trim())) {
                log.info("Ignoring qrcode.updated because WhatsApp is already connected sellerId={}", sellerId);
                return;
            }
            log.info("WhatsApp QR code stored sellerId={} key={} ttlSeconds={}",
                    sellerId,
                    WHATSAPP_QRCODE_KEY_PREFIX + sellerId,
                    WHATSAPP_QRCODE_TTL.toSeconds());
        } catch (Exception exception) {
            log.warn("Failed to store WhatsApp QR code sellerId={} error={}",
                    sellerId,
                    logSafe(exception.getMessage()));
            return;
        }

        triggerFallbackSmsIfNeeded(sellerId);
    }

    private static boolean isQrCodeExpirationEvent(JsonNode rawWebhookNode, JsonNode dataNode) {
        for (JsonNode node : new JsonNode[] {rawWebhookNode, dataNode, dataNode.path("qrcode")}) {
            if (node == null || node.isNull() || node.isMissingNode()) {
                continue;
            }
            JsonNode expired = node.get("expired");
            if (expired != null && expired.isBoolean() && expired.asBoolean()) {
                return true;
            }
            for (String field : new String[] {"status", "state", "message", "reason", "statusReason"}) {
                JsonNode value = node.get(field);
                if (value != null && value.isTextual()) {
                    String normalized = value.asText().toLowerCase(Locale.ROOT);
                    if (normalized.contains("qr_expired")
                            || normalized.contains("qrcode_expired")
                            || normalized.contains("qr code expired")
                            || normalized.contains("qrcode expired")
                            || normalized.contains("qr expiration")
                            || normalized.contains("qrcode expiration")) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private boolean storeQrCodeUnlessConnected(UUID sellerId, String qrCodeBase64) {
        return sellerPersistenceService.markOnboardingQrReady(sellerId, qrCodeBase64, WHATSAPP_QRCODE_TTL);
    }

    private void triggerFallbackSmsIfNeeded(UUID sellerId) {
        Boolean firstAlert = null;
        try {
            firstAlert = redisTemplate.opsForValue()
                    .setIfAbsent(WHATSAPP_QRCODE_ALERT_KEY_PREFIX + sellerId, "1", WHATSAPP_QRCODE_ALERT_TTL);
        } catch (Exception exception) {
            log.warn("Failed to set WhatsApp QR alert flag sellerId={} error={}",
                    sellerId,
                    logSafe(exception.getMessage()));
        }

        if (firstAlert != null && !firstAlert) {
            return;
        }

        String sellerPhone = resolveSellerPhone(sellerId);
        if (!StringUtils.hasText(sellerPhone)) {
            log.warn("Skipping fallback SMS because seller phone is missing sellerId={}", sellerId);
            return;
        }

        smsNotificationService.sendFallbackSms(sellerPhone, FALLBACK_SMS_MESSAGE);
    }

    private String resolveSellerPhone(UUID sellerId) {
        try {
            return sellerRepository.findById(sellerId)
                    .map(Seller::getPersonalPhone)
                    .map(PhoneNormalizer::normalizeMoroccan)
                    .filter(StringUtils::hasText)
                    .orElse(null);
        } catch (Exception exception) {
            log.warn("Failed to resolve seller phone sellerId={} error={}",
                    sellerId,
                    logSafe(exception.getMessage()));
            return null;
        }
    }

    private boolean isWhatsAppAiEnabled(UUID sellerId) {
        if (sellerId == null) return false;
        try {
            return sellerRepository.findById(sellerId)
                    .map(Seller::isWhatsappAiEnabled)
                    .orElse(true);
        } catch (Exception ex) {
            log.warn("Failed to check whatsapp_ai_enabled for sellerId={}, defaulting to true", sellerId, ex);
            return true;
        }
    }

    private String resolveInstanceNameSafe(UUID sellerId, String candidateInstanceName) {
        if (StringUtils.hasText(candidateInstanceName)) {
            return candidateInstanceName;
        }
        try {
            String redisName = redisTemplate.opsForValue().get(WHATSAPP_INSTANCE_KEY_PREFIX + sellerId);
            if (StringUtils.hasText(redisName)) {
                return redisName;
            }
            return sellerRepository.findById(sellerId)
                    .map(Seller::getWhatsAppInstanceName)
                    .filter(StringUtils::hasText)
                    .orElse("smarttijara-" + sellerId);
        } catch (Exception e) {
            return "smarttijara-" + sellerId;
        }
    }

    private static String extractQrCodeImageBase64(JsonNode rawWebhookNode) {
        String qrCode = extractQrCode(rawWebhookNode);
        if (!StringUtils.hasText(qrCode)) {
            return null;
        }
        return normalizeQrValueToImageBase64(qrCode);
    }

    private static String extractQrCode(JsonNode rawWebhookNode) {
        if (rawWebhookNode == null || rawWebhookNode.isNull() || rawWebhookNode.isMissingNode()) {
            return null;
        }

        JsonNode dataNode = rawWebhookNode.path("data");
        String qrCode = extractQrField(dataNode, QRCODE_FIELDS);
        if (!StringUtils.hasText(qrCode)) {
            qrCode = extractQrField(rawWebhookNode, QRCODE_FIELDS);
        }

        return StringUtils.hasText(qrCode) ? qrCode.trim() : null;
    }

    private static String extractQrField(JsonNode node, List<String> candidates) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return null;
        }

        for (String candidate : candidates) {
            JsonNode valueNode = node.get(candidate);
            String value = extractQrValue(valueNode);
            if (StringUtils.hasText(value)) {
                return value;
            }
        }

        return null;
    }

    private static String extractQrValue(JsonNode valueNode) {
        if (valueNode == null || valueNode.isNull() || valueNode.isMissingNode()) {
            return null;
        }
        if (valueNode.isTextual() || valueNode.isValueNode()) {
            return valueNode.asText();
        }
        if (valueNode.isArray()) {
            for (JsonNode element : valueNode) {
                String nested = extractQrValue(element);
                if (StringUtils.hasText(nested)) {
                    return nested;
                }
            }
            return null;
        }
        if (valueNode.isObject()) {
            for (String nestedField : QRCODE_FIELDS) {
                String nested = extractQrValue(valueNode.get(nestedField));
                if (StringUtils.hasText(nested)) {
                    return nested;
                }
            }
        }
        return null;
    }

    private static String normalizeQrValueToImageBase64(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }

        String candidate = value.trim();
        int commaIndex = candidate.indexOf(',');
        if (candidate.regionMatches(true, 0, "data:image/", 0, "data:image/".length()) && commaIndex >= 0) {
            candidate = candidate.substring(commaIndex + 1).trim();
        }

        if (looksLikeImageBase64(candidate)) {
            return candidate;
        }

        return renderQrPayloadAsBase64(candidate);
    }

    private static boolean looksLikeImageBase64(String candidate) {
        try {
            byte[] decoded = Base64.getDecoder().decode(candidate);
            return hasPrefix(decoded, (byte) 0x89, (byte) 0x50, (byte) 0x4E, (byte) 0x47)
                    || hasPrefix(decoded, (byte) 0xFF, (byte) 0xD8, (byte) 0xFF)
                    || hasPrefix(decoded, (byte) 0x47, (byte) 0x49, (byte) 0x46)
                    || hasPrefix(decoded, (byte) 0x52, (byte) 0x49, (byte) 0x46, (byte) 0x46);
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    private static boolean hasPrefix(byte[] value, byte... prefix) {
        if (value.length < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if (value[i] != prefix[i]) {
                return false;
            }
        }
        return true;
    }

    private static String renderQrPayloadAsBase64(String qrPayload) {
        try {
            BufferedImage image = MatrixToImageWriter.toBufferedImage(
                    new QRCodeWriter().encode(qrPayload, BarcodeFormat.QR_CODE, QR_IMAGE_SIZE, QR_IMAGE_SIZE)
            );
            ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
            ImageIO.write(image, "PNG", outputStream);
            return Base64.getEncoder().encodeToString(outputStream.toByteArray());
        } catch (WriterException | IOException exception) {
            log.warn("Failed to render raw WhatsApp QR payload as image error={}", logSafe(exception.getMessage()));
            return null;
        }
    }

    private static String maskPhone(String phone) {
        if (!StringUtils.hasText(phone) || phone.length() < 4) {
            return "****";
        }
        return "****" + phone.substring(phone.length() - 4);
    }

    private static String logSafe(Object value) {
        return value == null ? null : LogSanitizer.sanitize(String.valueOf(value));
    }

    private static String extractSenderPhone(String remoteJid) {
        int atIndex = remoteJid.indexOf('@');
        String user = atIndex > 0 ? remoteJid.substring(0, atIndex) : remoteJid;
        int colonIndex = user.indexOf(':');
        if (colonIndex > 0) {
            user = user.substring(0, colonIndex);
        }
        return PhoneNormalizer.normalizeMoroccan(user);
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

    private static EvolutionWebhookPayload.AudioMessage extractAudioMessage(EvolutionWebhookPayload.MessageContent messageContent) {
        return messageContent != null ? messageContent.audioMessage() : null;
    }

    private static EvolutionWebhookPayload.ImageMessage extractImageMessage(EvolutionWebhookPayload.MessageContent messageContent) {
        return messageContent != null ? messageContent.imageMessage() : null;
    }

    private static MediaMessageInfo extractMediaMessage(
            EvolutionWebhookPayload.MessageContent messageContent,
            JsonNode rawWebhookMessage
    ) {
        EvolutionWebhookPayload.AudioMessage parsedAudio = extractAudioMessage(messageContent);
        JsonNode rawAudioNode = findMediaMessageNode(rawWebhookMessage != null ? rawWebhookMessage.path("message") : null, "audioMessage");

        if (parsedAudio != null || rawAudioNode != null) {
            String mediaKey = extractMediaKey(parsedAudio != null ? parsedAudio.mediaKey() : null, rawAudioNode);
            String mimetype = extractMimetype(parsedAudio != null ? parsedAudio.mimetype() : null, rawAudioNode);
            Integer seconds = extractSeconds(parsedAudio, rawAudioNode);
            return new MediaMessageInfo("audio", mediaKey, mimetype, seconds);
        }

        EvolutionWebhookPayload.ImageMessage parsedImage = extractImageMessage(messageContent);
        JsonNode rawImageNode = findMediaMessageNode(rawWebhookMessage != null ? rawWebhookMessage.path("message") : null, "imageMessage");

        if (parsedImage == null && rawImageNode == null) {
            return null;
        }

        String mediaKey = extractMediaKey(parsedImage != null ? parsedImage.mediaKey() : null, rawImageNode);
        String mimetype = extractMimetype(parsedImage != null ? parsedImage.mimetype() : null, rawImageNode);
        return new MediaMessageInfo("image", mediaKey, mimetype, null);
    }

    private static JsonNode findMediaMessageNode(JsonNode messageContainer, String mediaFieldName) {
        if (messageContainer == null || messageContainer.isNull() || messageContainer.isMissingNode()) {
            return null;
        }

        JsonNode directMedia = messageContainer.get(mediaFieldName);
        if (directMedia != null && !directMedia.isNull()) {
            return directMedia;
        }

        for (String wrapperField : List.of(
                "ephemeralMessage",
                "viewOnceMessage",
                "viewOnceMessageV2",
                "viewOnceMessageV2Extension"
        )) {
            JsonNode wrappedMessage = messageContainer.path(wrapperField).path("message");
            JsonNode nestedMedia = findMediaMessageNode(wrappedMessage, mediaFieldName);
            if (nestedMedia != null) {
                return nestedMedia;
            }
        }

        return null;
    }

    private static String extractMediaKey(String parsedMediaKey, JsonNode rawMediaNode) {
        if (StringUtils.hasText(parsedMediaKey)) {
            return parsedMediaKey;
        }
        if (rawMediaNode == null || rawMediaNode.isNull() || rawMediaNode.isMissingNode()) {
            return null;
        }

        JsonNode mediaKeyNode = rawMediaNode.get("mediaKey");
        if (mediaKeyNode == null || mediaKeyNode.isNull()) {
            return null;
        }
        if (mediaKeyNode.isTextual()) {
            return mediaKeyNode.asText();
        }

        JsonNode wrappedMediaKey = mediaKeyNode.get("mediaKey");
        if (wrappedMediaKey != null && wrappedMediaKey.isTextual()) {
            return wrappedMediaKey.asText();
        }

        return mediaKeyNode.toString();
    }

    private static String extractMimetype(String parsedMimetype, JsonNode rawMediaNode) {
        if (StringUtils.hasText(parsedMimetype)) {
            return parsedMimetype;
        }
        if (rawMediaNode == null || rawMediaNode.isNull() || rawMediaNode.isMissingNode()) {
            return null;
        }
        JsonNode mimetype = rawMediaNode.get("mimetype");
        return mimetype != null && mimetype.isTextual() ? mimetype.asText() : null;
    }

    private static Integer extractSeconds(EvolutionWebhookPayload.AudioMessage parsedAudio, JsonNode rawAudioNode) {
        if (parsedAudio != null && parsedAudio.seconds() != null) {
            return parsedAudio.seconds();
        }
        if (rawAudioNode == null || rawAudioNode.isNull() || rawAudioNode.isMissingNode()) {
            return null;
        }
        JsonNode seconds = rawAudioNode.get("seconds");
        return seconds != null && seconds.canConvertToInt() ? seconds.asInt() : null;
    }

    private static String defaultMimetypeIfBlank(String messageType, String mimetype) {
        if (StringUtils.hasText(mimetype)) {
            return mimetype;
        }
        return "image".equals(messageType) ? "image/jpeg" : "audio/ogg; codecs=opus";
    }

    private static Map<String, JsonNode> buildRawWebhookMessagesById(JsonNode rawWebhookNode) {
        Map<String, JsonNode> rawMessagesById = new HashMap<>();
        if (rawWebhookNode == null || rawWebhookNode.isNull() || rawWebhookNode.isMissingNode()) {
            return rawMessagesById;
        }

        JsonNode dataNode = rawWebhookNode.path("data");
        if (dataNode.isMissingNode() || dataNode.isNull()) {
            addRawWebhookMessage(rawMessagesById, rawWebhookNode);
            return rawMessagesById;
        }

        JsonNode rawMessages = dataNode.path("messages");
        if (rawMessages.isArray()) {
            for (JsonNode rawMessage : rawMessages) {
                addRawWebhookMessage(rawMessagesById, rawMessage);
            }
        }

        if (rawMessagesById.isEmpty()) {
            addRawWebhookMessage(rawMessagesById, dataNode);
        }

        return rawMessagesById;
    }

    private static void addRawWebhookMessage(Map<String, JsonNode> rawMessagesById, JsonNode rawWebhookMessage) {
        if (rawWebhookMessage == null || rawWebhookMessage.isNull() || rawWebhookMessage.isMissingNode()) {
            return;
        }

        String messageId = rawWebhookMessage.path("key").path("id").asText(null);
        if (StringUtils.hasText(messageId)) {
            rawMessagesById.put(messageId, rawWebhookMessage);
        }
    }

    private static JsonNode resolveRawWebhookMessage(String messageId, Map<String, JsonNode> rawWebhookMessagesById) {
        if (StringUtils.hasText(messageId)) {
            JsonNode rawMessage = rawWebhookMessagesById.get(messageId);
            if (rawMessage != null) {
                return rawMessage;
            }
        }

        if (rawWebhookMessagesById.size() == 1) {
            return rawWebhookMessagesById.values().iterator().next();
        }

        return null;
    }

    static Instant sourceOccurredAt(JsonNode rawMessage) {
        if (rawMessage == null) return null;
        JsonNode timestamp = rawMessage.path("messageTimestamp");
        String value = timestamp.isIntegralNumber() || timestamp.isTextual() ? timestamp.asText() : "";
        if (!value.matches("[0-9]{1,12}")) return null;
        try {
            return Instant.ofEpochSecond(Long.parseLong(value));
        } catch (RuntimeException invalid) {
            return null;
        }
    }

    private String resolveStoreName(UUID sellerId) {
        String storeName = redisTemplate.opsForValue().get(SELLER_NAME_KEY_PREFIX + sellerId);
        return StringUtils.hasText(storeName) ? storeName.trim() : DEFAULT_STORE_NAME;
    }

    private String resolveGhostInstanceName(UUID sellerId, EvolutionWebhookPayload payload) {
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

    private record MediaMessageInfo(
            String messageType,
            String mediaKey,
            String mimetype,
            Integer seconds
    ) {
    }
}
