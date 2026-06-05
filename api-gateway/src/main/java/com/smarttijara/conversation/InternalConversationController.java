package com.smarttijara.conversation;

import com.smarttijara.auth.Seller;
import com.smarttijara.auth.SellerRepository;
import com.smarttijara.common.LogSanitizer;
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

    private static final String DASHBOARD_OVERVIEW_CACHE_KEY_PREFIX = "smarttijara:dashboard:overview:";

    private final ConversationService conversationService;
    private final SellerRepository sellerRepository;
    private final EvolutionApiService evolutionApiService;
    private final StringRedisTemplate redisTemplate;

    @Qualifier("escalationNotificationExecutor")
    private final Executor escalationNotificationExecutor;

    /** Exposed for tests to await async notification completion. */
    CompletableFuture<Void> notifyFuture;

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

    /**
     * Strips WhatsApp Markdown formatting characters (*, _, ~, `) from template values.
     */
    private static String sanitizeWhatsAppTemplate(String value) {
        if (value == null) {
            return null;
        }
        return value.replace('*', ' ')
                .replace('_', ' ')
                .replace('~', ' ')
                .replace('`', ' ')
                .replace('\r', ' ')
                .replace('\n', ' ');
    }

    private static String buildUrgentAlertMessage(EscalationRequest request) {
        return """
                ⚠️ *تنبيه عاجل من SmartTijara*

                المساعد الذكي توقف عن الرد التلقائي على الزبون (*%s*) بسبب ضغط تقني.
                رقم الخطأ: `%s`

                📥 *المحادثة تحولت الآن إلى الوضع اليدوي.* يرجى الدخول إلى لوحة التحكم فوراً ومتابعة الكلام مع الزبون لحماية البيعة.
                💡 *ملاحظة*: عند إنهاء الحوار اليدوي، اضغط على 'Release AI' من لوحة التحكم لإعادة تفعيل المجيب الآلي.
                """.formatted(
                sanitizeWhatsAppTemplate(request.userId()),
                sanitizeWhatsAppTemplate(request.correlationId())
        );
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
