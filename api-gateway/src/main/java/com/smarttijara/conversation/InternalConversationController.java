package com.smarttijara.conversation;

import com.smarttijara.auth.Seller;
import com.smarttijara.auth.SellerRepository;
import com.smarttijara.common.LogSanitizer;
import com.smarttijara.notification.SellerNotificationDTOs.UrgentEscalationAlert;
import com.smarttijara.notification.SellerNotificationService;
import com.smarttijara.webhook.EvolutionApiService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Slf4j
@RestController
@RequestMapping("/api/internal/conversations")
@RequiredArgsConstructor
public class InternalConversationController {

    private static final String DASHBOARD_OVERVIEW_CACHE_KEY_PREFIX = "smarttijara:dashboard:overview:v6:";

    private final ConversationService conversationService;
    private final SellerRepository sellerRepository;
    private final EvolutionApiService evolutionApiService;
    private final StringRedisTemplate redisTemplate;

    @Qualifier("escalationNotificationExecutor")
    private final Executor escalationNotificationExecutor;

    private SellerNotificationService sellerNotificationService;

    /** Exposed for tests to await async notification completion. */
    CompletableFuture<Void> notifyFuture;

    @Autowired(required = false)
    public void setSellerNotificationService(SellerNotificationService sellerNotificationService) {
        this.sellerNotificationService = sellerNotificationService;
    }

    @PostMapping("/escalate")
    public ResponseEntity<ConversationDTOs.EscalationResponse> escalate(
            @Valid @RequestBody EscalationRequest request
    ) {
        String requestedStatus = request.status().trim().toUpperCase(Locale.ROOT);
        if (!MessageClassifier.REQUIRES_ATTENTION.equals(requestedStatus)) {
            log.warn("Ignoring unsupported escalation status — escalation blocked sellerId={} userId={} requestedStatus={} correlationId={}",
                    request.sellerId(),
                    LogSanitizer.sanitize(request.userId()),
                    LogSanitizer.sanitize(request.status()),
                    LogSanitizer.sanitize(request.correlationId()));
            return ResponseEntity.ok(ConversationDTOs.EscalationResponse.ignored(
                    ConversationDTOs.EscalationResponse.REASON_UNSUPPORTED_STATUS));
        }

        try {
            ConversationDTOs.ConversationSummary summary = conversationService.escalateToRequiresAttention(
                    request.sellerId(),
                    request.userId(),
                    request.reason()
            );
            invalidateDashboardOverviewCache(request.sellerId());
            recordInAppEscalationAlert(request, summary);
            log.info("Conversation escalated by AI safety net sellerId={} userId={} conversationId={} correlationId={}",
                    request.sellerId(),
                    LogSanitizer.sanitize(request.userId()),
                    summary.id(),
                    LogSanitizer.sanitize(request.correlationId()));
            notifyFuture = notifySellerBestEffort(request);
            return ResponseEntity.ok(ConversationDTOs.EscalationResponse.applied(summary.id()));
        } catch (SellerDeletedException ex) {
            log.info("Escalation skipped: seller was deleted sellerId={} correlationId={}",
                    ex.getSellerId(), LogSanitizer.sanitize(request.correlationId()));
            return ResponseEntity.ok(ConversationDTOs.EscalationResponse.ignored(
                    ConversationDTOs.EscalationResponse.REASON_SELLER_DELETED));
        }
    }

    private void recordInAppEscalationAlert(
            EscalationRequest request, ConversationDTOs.ConversationSummary summary) {
        if (sellerNotificationService == null || summary == null) {
            return;
        }
        if (!MessageClassifier.REQUIRES_ATTENTION.equals(summary.status())) {
            return;
        }
        EscalationMotif motif = classifyMotif(request.correlationId(), request.reason());
        sellerNotificationService.recordUrgentEscalation(new UrgentEscalationAlert(
                request.sellerId(),
                summary.id(),
                summary.customerName(),
                request.userId(),
                summary.channel(),
                motif.name(),
                request.reason()
        ));
    }

    private void invalidateDashboardOverviewCache(UUID sellerId) {
        try {
            redisTemplate.delete(DASHBOARD_OVERVIEW_CACHE_KEY_PREFIX + sellerId);
        } catch (Exception exception) {
            log.warn("Failed to invalidate dashboard overview cache after escalation sellerId={} error={}",
                    sellerId,
                    LogSanitizer.sanitize(exception.getMessage()));
        }
    }

    /**
     * Sends the WhatsApp alert to the seller asynchronously on a dedicated pool.
     * Returns the CompletableFuture so tests can await completion.
     */
    CompletableFuture<Void> notifySellerBestEffort(EscalationRequest request) {
        return CompletableFuture.runAsync(() -> doNotifySellerBestEffort(request), escalationNotificationExecutor)
                .exceptionally(throwable -> {
                    log.error("Async seller notification task failed sellerId={} correlationId={} error={}",
                            request.sellerId(),
                            LogSanitizer.sanitize(request.correlationId()),
                            LogSanitizer.sanitize(throwable.getMessage()),
                            throwable);
                    return null;
                });
    }

    private void doNotifySellerBestEffort(EscalationRequest request) {
        try {
            Seller seller = sellerRepository.findById(request.sellerId()).orElse(null);
            if (seller == null) {
                log.warn("Skipping AI terminal failure alert because seller was not found sellerId={} correlationId={}",
                        request.sellerId(), LogSanitizer.sanitize(request.correlationId()));
                return;
            }

            String sellerPhone = seller.getPhoneNumber();
            if (!StringUtils.hasText(sellerPhone)) {
                log.warn("Skipping AI terminal failure alert because seller phone is missing sellerId={} correlationId={}",
                        request.sellerId(), LogSanitizer.sanitize(request.correlationId()));
                return;
            }

            evolutionApiService.sendTextMessage(
                    request.sellerId(),
                    sellerPhone.trim(),
                    buildUrgentAlertMessage(request)
            );
            log.info("AI terminal failure alert sent to seller sellerId={} correlationId={}",
                    request.sellerId(), LogSanitizer.sanitize(request.correlationId()));
        } catch (Exception exception) {
            log.error("Failed to send AI terminal failure alert; escalation remains acknowledged sellerId={} correlationId={} error={}",
                    request.sellerId(),
                    LogSanitizer.sanitize(request.correlationId()),
                    LogSanitizer.sanitize(exception.getMessage()),
                    exception);
        }
    }

    public enum EscalationMotif {
        TAKEOVER,
        COMPLAINT,
        TECHNICAL_ERROR,
        GENERAL
    }

    static String sanitizeWhatsAppTemplate(String value) {
        return EscalationAlertFormatter.sanitizeWhatsAppTemplate(value);
    }

    static EscalationMotif classifyMotif(String correlationId, String reason) {
        return EscalationAlertFormatter.classifyMotif(correlationId, reason);
    }

    static String buildUrgentAlertMessage(EscalationRequest request) {
        return EscalationAlertFormatter.buildUrgentAlertMessage(request);
    }

    public record EscalationRequest(
            @NotNull UUID sellerId,
            @NotBlank @Size(max = 64) String userId,
            @NotBlank @Size(max = 32) String status,
            @NotBlank @Size(max = 100) String correlationId,
            @Size(max = 500) String reason
    ) {
    }
}
