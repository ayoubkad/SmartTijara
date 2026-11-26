package com.smarttijara.webhook;

import com.smarttijara.auth.Seller;
import com.smarttijara.auth.SellerRepository;
import com.smarttijara.common.PhoneNormalizer;
import com.smarttijara.notification.SmsNotificationService;
import java.time.Duration;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/** Shared seller lookup, Redis cache invalidation, and QR disconnect SMS alerts for webhook handlers. */
@Component
@RequiredArgsConstructor
@Slf4j
class WhatsAppOnboardingSupport {
    private static final Duration WHATSAPP_QRCODE_ALERT_TTL = Duration.ofMinutes(30);
    private static final String DASHBOARD_OVERVIEW_CACHE_KEY_PREFIX = "smarttijara:dashboard:overview:v6:";
    private static final String WHATSAPP_QRCODE_ALERT_KEY_PREFIX = "smarttijara:whatsapp:qrcode:alerted:";
    private static final String WHATSAPP_INSTANCE_KEY_PREFIX = "smarttijara:wa:instance:";
    private static final String FALLBACK_SMS_MESSAGE =
            "Alerte SmartTijara : Votre assistant IA est en pause suite à une déconnexion WhatsApp. "
                    + "Rendez-vous sur votre tableau de bord pour scanner le nouveau QR code.";

    private final StringRedisTemplate redisTemplate;
    private final SellerRepository sellerRepository;
    private final SmsNotificationService smsNotificationService;

    StringRedisTemplate redis() {
        return redisTemplate;
    }

    void invalidateDashboardOverviewCache(UUID sellerId) {
        try {
            redisTemplate.delete(DASHBOARD_OVERVIEW_CACHE_KEY_PREFIX + sellerId);
        } catch (Exception exception) {
            log.warn("Failed to invalidate dashboard overview cache sellerId={} error={}",
                    sellerId, EvolutionWebhookParser.logSafe(exception.getMessage()));
        }
    }

    boolean isWhatsAppAiEnabled(UUID sellerId) {
        if (sellerId == null) {
            return false;
        }
        try {
            return sellerRepository.findById(sellerId)
                    .map(Seller::isWhatsappAiEnabled)
                    .orElse(true);
        } catch (Exception ex) {
            log.warn("Failed to check whatsapp_ai_enabled for sellerId={}, defaulting to true", sellerId, ex);
            return true;
        }
    }

    String resolveInstanceNameSafe(UUID sellerId, String candidateInstanceName) {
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
        } catch (Exception ignored) {
            return "smarttijara-" + sellerId;
        }
    }

    void triggerFallbackSmsIfNeeded(UUID sellerId) {
        if (!acquireQrAlertSlot(sellerId)) {
            return;
        }
        String sellerPhone = resolveSellerPhone(sellerId);
        if (!StringUtils.hasText(sellerPhone)) {
            log.warn("Skipping fallback SMS because seller phone is missing sellerId={}", sellerId);
            return;
        }
        smsNotificationService.sendFallbackSms(sellerPhone, FALLBACK_SMS_MESSAGE);
    }

    private boolean acquireQrAlertSlot(UUID sellerId) {
        Boolean firstAlert = null;
        try {
            firstAlert = redisTemplate.opsForValue()
                    .setIfAbsent(WHATSAPP_QRCODE_ALERT_KEY_PREFIX + sellerId, "1", WHATSAPP_QRCODE_ALERT_TTL);
        } catch (Exception exception) {
            log.warn("Failed to set WhatsApp QR alert flag sellerId={} error={}",
                    sellerId, EvolutionWebhookParser.logSafe(exception.getMessage()));
        }
        return firstAlert == null || firstAlert;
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
                    sellerId, EvolutionWebhookParser.logSafe(exception.getMessage()));
            return null;
        }
    }
}
