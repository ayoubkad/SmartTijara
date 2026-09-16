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

    private static final String DASHBOARD_OVERVIEW_CACHE_KEY_PREFIX = "smarttijara:dashboard:overview:v4:";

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

    public enum EscalationMotif {
        TAKEOVER,
        COMPLAINT,
        TECHNICAL_ERROR,
        GENERAL
    }

    /**
     * Strips WhatsApp Markdown formatting characters (*, _, ~, `) from template values.
     */
    static String sanitizeWhatsAppTemplate(String value) {
        if (value == null) {
            return "";
        }
        return value.replace('*', ' ')
                .replace('_', ' ')
                .replace('~', ' ')
                .replace('`', ' ')
                .replace('\r', ' ')
                .replace('\n', ' ')
                .trim();
    }

    static EscalationMotif classifyMotif(String correlationId, String reason) {
        String corr = correlationId != null ? correlationId.trim().toUpperCase(Locale.ROOT) : "";
        String rsn = reason != null ? reason.trim().toLowerCase(Locale.ROOT) : "";

        // 1. Takeover / Human handoff
        if (corr.contains("TAKEOVER") || corr.contains("HANDOFF") || corr.contains("HUMAN") || corr.contains("MANUAL")) {
            return EscalationMotif.TAKEOVER;
        }
        if (containsAny(rsn,
                "takeover", "handoff", "human", "manual", "live agent", "human intervention",
                "تدخل بشري", "تدخل يدوي", "طلب تدخل", "تحدث مع", "نهضر مع", "نهضر", "إدارة", "ادارة",
                "مول المحل", "مول محال", "صاحب المحل", "شكون هنا", "بنادم")) {
            return EscalationMotif.TAKEOVER;
        }

        // 2. Complaint / Dispute / Return
        if (containsAny(rsn,
                "مشكل", "غلط", "ما خدمتش", "ماخدمتش", "إرجاع", "ارجاع", "شكاية", "شكوى", "خاسر", "ناقص", "تبديل",
                "complaint", "dispute", "problem", "return", "refund", "damaged", "defect", "reclamation", "litige", "broken")) {
            return EscalationMotif.COMPLAINT;
        }

        // 3. Technical Error / AI Failure / Quota / Timeout
        if (corr.startsWith("ERR-") || corr.contains("ERROR") || corr.contains("FAIL") || corr.contains("TIMEOUT") || corr.contains("QUOTA") || corr.contains("500") || corr.contains("503") || corr.contains("CRASH")) {
            return EscalationMotif.TECHNICAL_ERROR;
        }
        if (containsAny(rsn,
                "timeout", "quota", "gemini", "error", "exception", "failure", "rate limit", "exhausted", "crash", "down",
                "503", "500", "internal error", "terminal", "ضغط تقني", "عطل", "بان")) {
            return EscalationMotif.TECHNICAL_ERROR;
        }

        return EscalationMotif.GENERAL;
    }

    private static boolean containsAny(String text, String... keywords) {
        if (!StringUtils.hasText(text)) {
            return false;
        }
        for (String kw : keywords) {
            if (text.contains(kw)) {
                return true;
            }
        }
        return false;
    }

    static String buildUrgentAlertMessage(EscalationRequest request) {
        String safeUser = sanitizeWhatsAppTemplate(request.userId());
        String safeCorr = sanitizeWhatsAppTemplate(request.correlationId());
        String safeReason = sanitizeWhatsAppTemplate(request.reason());

        EscalationMotif motif = classifyMotif(request.correlationId(), request.reason());

        return switch (motif) {
            case TAKEOVER -> {
                String displayReason = StringUtils.hasText(safeReason) ? safeReason : "طلب التحدث مع الإدارة أو تدخل يدوي";
                yield """
                        👤 *طلب تدخل بشري - SmartTijara*

                        الزبون (*%s*) طلب التحدث مع مسؤول أو تم تحويل المحادثة للتدخل البشري.
                        📌 *السبب*: %s
                        رقم المرجع: `%s`

                        📥 *المحادثة تحولت الآن إلى الوضع اليدوي.* يرجى الدخول إلى لوحة التحكم فوراً ومتابعة الكلام مع الزبون لخدمته وإتمام الطلب.
                        💡 *ملاحظة*: عند إنهاء الحوار اليدوي، اضغط على 'Release AI' من لوحة التحكم لإعادة تفعيل المجيب الآلي.
                        """.formatted(safeUser, displayReason, safeCorr).trim();
            }
            case COMPLAINT -> {
                String displayReason = StringUtils.hasText(safeReason) ? safeReason : "شكاية أو مشكل من طرف الزبون";
                yield """
                        🚨 *تنبيه شكاية / مشكل زبون - SmartTijara*

                        تم رصد شكاية أو مشكل من الزبون (*%s*) يتطلب تدخلاً سريعاً.
                        ⚠️ *طبيعة المشكل*: %s
                        رقم المرجع: `%s`

                        📥 *المحادثة تحولت الآن إلى الوضع اليدوي.* يرجى الدخول إلى لوحة التحكم فوراً لمعالجة المشكل وحماية رضى الزبون.
                        💡 *ملاحظة*: عند إنهاء الحوار اليدوي، اضغط على 'Release AI' من لوحة التحكم لإعادة تفعيل المجيب الآلي.
                        """.formatted(safeUser, displayReason, safeCorr).trim();
            }
            case TECHNICAL_ERROR -> {
                String details = "";
                if (StringUtils.hasText(safeReason) && !safeReason.equalsIgnoreCase(safeCorr)) {
                    details = "\nتفاصيل الخطأ: " + safeReason;
                }
                yield """
                        ⚠️ *تنبيه عاجل من SmartTijara: عطل تقني*

                        المساعد الذكي توقف عن الرد التلقائي على الزبون (*%s*) بسبب ضغط أو عطل تقني.%s
                        رقم الخطأ: `%s`

                        📥 *المحادثة تحولت الآن إلى الوضع اليدوي.* يرجى الدخول إلى لوحة التحكم فوراً ومتابعة الكلام مع الزبون لحماية البيعة.
                        💡 *ملاحظة*: عند إنهاء الحوار اليدوي، اضغط على 'Release AI' من لوحة التحكم لإعادة تفعيل المجيب الآلي.
                        """.formatted(safeUser, details, safeCorr).trim();
            }
            case GENERAL -> {
                String displayReason = StringUtils.hasText(safeReason) ? safeReason : "تصعيد تلقائي للمحادثة";
                yield """
                        ⚠️ *تنبيه عاجل من SmartTijara*

                        المساعد الذكي قام بتصعيد المحادثة مع الزبون (*%s*) وتتطلب تدخلاً يدوياً.
                        📌 *السبب*: %s
                        رقم المرجع: `%s`

                        📥 *المحادثة تحولت الآن إلى الوضع اليدوي.* يرجى الدخول إلى لوحة التحكم فوراً ومتابعة الكلام مع الزبون لحماية البيعة.
                        💡 *ملاحظة*: عند إنهاء الحوار اليدوي، اضغط على 'Release AI' من لوحة التحكم لإعادة تفعيل المجيب الآلي.
                        """.formatted(safeUser, displayReason, safeCorr).trim();
            }
        };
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
