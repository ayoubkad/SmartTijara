package com.smarttijara.auth;

import com.smarttijara.exception.EvolutionApiException;
import com.smarttijara.webhook.WhatsAppRedisStatePublisher;
import java.time.Duration;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

@Slf4j
@Service
@RequiredArgsConstructor
public class WhatsAppProvisioningService {

    private static final String INSTANCE_KEY_PREFIX = "smarttijara:wa:instance:";
    private static final String WHATSAPP_STATUS_KEY_PREFIX = "smarttijara:wa:status:";
    private static final String WHATSAPP_QR_KEY_PREFIX = "smarttijara:wa:qr:";
    private static final String WHATSAPP_ERROR_KEY_PREFIX = "smarttijara:wa:error:";
    private static final Duration WHATSAPP_QRCODE_TTL = Duration.ofSeconds(120);

    private final EvolutionOnboardingClient evolutionOnboardingClient;
    private final EvolutionInstanceWebhookConfigurer evolutionInstanceWebhookConfigurer;
    private final StringRedisTemplate redisTemplate;
    private final WhatsAppRedisStatePublisher whatsAppRedisStatePublisher;

    @Async
    public void provisionSellerInstance(UUID sellerId, String defaultInstanceName) {
        String statusKey = WHATSAPP_STATUS_KEY_PREFIX + sellerId;
        redisTemplate.opsForValue().set(statusKey, AuthDTOs.WhatsAppProvisioningStatus.PROVISIONING.name());

        try {
            String qrCode = provisionAndFetchQr(sellerId, defaultInstanceName);
            redisTemplate.opsForValue().set(WHATSAPP_QR_KEY_PREFIX + sellerId, qrCode, WHATSAPP_QRCODE_TTL);
            redisTemplate.delete(WHATSAPP_ERROR_KEY_PREFIX + sellerId);
            redisTemplate.opsForValue().set(statusKey, WhatsAppRedisStatePublisher.STATUS_AWAITING_SCAN);
            whatsAppRedisStatePublisher.recordQrUpdated(sellerId);
        } catch (RuntimeException exception) {
            log.error("WhatsApp provisioning failed sellerId={}", sellerId, exception);
            redisTemplate.opsForValue().set(statusKey, AuthDTOs.WhatsAppProvisioningStatus.FAILED.name());
            redisTemplate.opsForValue().set(WHATSAPP_ERROR_KEY_PREFIX + sellerId, resolveErrorDetail(exception));
        }
    }

    private String provisionAndFetchQr(UUID sellerId, String defaultInstanceName) {
        String existingInstanceName = redisTemplate.opsForValue().get(INSTANCE_KEY_PREFIX + sellerId);
        String instanceName = StringUtils.hasText(existingInstanceName) ? existingInstanceName : defaultInstanceName;
        String immediateQrCode = null;

        if (!StringUtils.hasText(existingInstanceName)) {
            try {
                immediateQrCode = evolutionOnboardingClient.createInstance(instanceName);
            } catch (EvolutionApiException exception) {
                if (exception.status().value() != HttpStatus.CONFLICT.value()) {
                    throw exception;
                }
                log.warn("Evolution instance already exists, continuing with QR fetch sellerId={} instance={}",
                        sellerId, instanceName);
            }
            redisTemplate.opsForValue().set(INSTANCE_KEY_PREFIX + sellerId, instanceName);
        }

        evolutionInstanceWebhookConfigurer.synchronizeInstanceWebhook(instanceName, sellerId);

        if (StringUtils.hasText(immediateQrCode)) {
            return immediateQrCode;
        }
        return evolutionOnboardingClient.fetchQrCodeWithRetry(instanceName);
    }

    private static String resolveErrorDetail(RuntimeException exception) {
        if (exception instanceof EvolutionApiException evolutionApiException
                && StringUtils.hasText(evolutionApiException.detail())) {
            return evolutionApiException.detail();
        }
        if (StringUtils.hasText(exception.getMessage())) {
            return exception.getMessage();
        }
        return "WhatsApp provisioning failed.";
    }
}
