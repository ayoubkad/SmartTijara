package com.smarttijara.auth;

import com.smarttijara.exception.EvolutionApiException;
import com.smarttijara.webhook.WhatsAppRedisStatePublisher;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

@Slf4j
@Service
@RequiredArgsConstructor
public class WhatsAppProvisioningService {

    private static final String INSTANCE_KEY_PREFIX = "smarttijara:wa:instance:";
    private static final String PROVISIONING_LOCK_KEY_PREFIX = "smarttijara:wa:provisioning:lock:";
    private static final Duration WHATSAPP_QRCODE_TTL = Duration.ofSeconds(240);
    private static final Duration PROVISIONING_LOCK_TTL = Duration.ofMinutes(3);

    private static final RedisScript<Long> RELEASE_LOCK_SCRIPT = new DefaultRedisScript<>(
            """
            if redis.call('GET', KEYS[1]) == ARGV[1] then
                return redis.call('DEL', KEYS[1])
            end
            return 0
            """,
            Long.class
    );

    private final EvolutionOnboardingClient evolutionOnboardingClient;
    private final EvolutionInstanceWebhookConfigurer evolutionInstanceWebhookConfigurer;
    private final StringRedisTemplate redisTemplate;
    private final WhatsAppRedisStatePublisher whatsAppRedisStatePublisher;

    @Async
    public void provisionSellerInstance(UUID sellerId, String defaultInstanceName) {
        if (whatsAppRedisStatePublisher.isReady(sellerId)) {
            log.info("Skipping WhatsApp provisioning because seller is already connected sellerId={}", sellerId);
            return;
        }

        String lockKey = PROVISIONING_LOCK_KEY_PREFIX + sellerId;
        String lockToken = UUID.randomUUID().toString();
        if (!acquireProvisioningLock(lockKey, lockToken)) {
            log.info("WhatsApp provisioning is already running sellerId={}", sellerId);
            return;
        }

        try {
            if (!whatsAppRedisStatePublisher.beginProvisioningUnlessReady(sellerId)) {
                log.info("Skipping WhatsApp provisioning after lock because seller is already connected sellerId={}", sellerId);
                return;
            }

            String qrCode = provisionAndFetchQr(sellerId, defaultInstanceName);
            boolean stored = whatsAppRedisStatePublisher.storeQrCodeUnlessReady(sellerId, qrCode, WHATSAPP_QRCODE_TTL);
            if (!stored) {
                log.info("Discarded WhatsApp QR because seller connected before provisioning completed sellerId={}", sellerId);
            }
        } catch (EvolutionInstanceAlreadyConnectedException exception) {
            whatsAppRedisStatePublisher.markConnected(sellerId);
            log.info("Marked WhatsApp connected from Evolution connect response sellerId={} error={}",
                    sellerId,
                    exception.getMessage());
        } catch (RuntimeException exception) {
            try {
                String existingInstanceName = redisTemplate.opsForValue().get(INSTANCE_KEY_PREFIX + sellerId);
                String instanceName = StringUtils.hasText(existingInstanceName) ? existingInstanceName : defaultInstanceName;
                if (evolutionOnboardingClient.isInstanceConnected(instanceName)) {
                    whatsAppRedisStatePublisher.markConnected(sellerId);
                    log.info("Provisioning failed but instance is connected in Evolution API; marked as READY. sellerId={}", sellerId);
                    return;
                }
            } catch (Exception e) {
                log.warn("Fallback connection check failed sellerId={} error={}", sellerId, e.getMessage());
            }

            if (whatsAppRedisStatePublisher.isReady(sellerId)) {
                log.info("Ignoring WhatsApp provisioning failure because seller is already connected sellerId={} error={}",
                        sellerId,
                        exception.getMessage());
                return;
            }

            log.error("WhatsApp provisioning failed sellerId={}", sellerId, exception);
            whatsAppRedisStatePublisher.markFailedUnlessReady(sellerId, resolveErrorDetail(exception));
        } finally {
            releaseProvisioningLock(lockKey, lockToken);
        }
    }

    private String provisionAndFetchQr(UUID sellerId, String defaultInstanceName) {
        String existingInstanceName = redisTemplate.opsForValue().get(INSTANCE_KEY_PREFIX + sellerId);
        String instanceName = StringUtils.hasText(existingInstanceName) ? existingInstanceName : defaultInstanceName;
        String immediateQrCode = null;

        try {
            immediateQrCode = evolutionOnboardingClient.createInstance(instanceName);
        } catch (EvolutionApiException exception) {
            if (exception.status().value() != HttpStatus.CONFLICT.value()) {
                throw exception;
            }
            log.info("Evolution instance already exists, continuing with QR fetch sellerId={} instance={}",
                    sellerId, instanceName);
        }

        evolutionInstanceWebhookConfigurer.synchronizeInstanceWebhook(instanceName, sellerId);

        if (StringUtils.hasText(immediateQrCode)) {
            return immediateQrCode;
        }

        if (whatsAppRedisStatePublisher.isReady(sellerId)) {
            log.info("WhatsApp connected via webhook before QR fetch sellerId={}", sellerId);
            return null;
        }

        return evolutionOnboardingClient.fetchQrCodeWithRetry(instanceName);
    }

    private boolean acquireProvisioningLock(String lockKey, String lockToken) {
        Boolean acquired = redisTemplate.opsForValue().setIfAbsent(lockKey, lockToken, PROVISIONING_LOCK_TTL);
        return Boolean.TRUE.equals(acquired);
    }

    private void releaseProvisioningLock(String lockKey, String lockToken) {
        redisTemplate.execute(RELEASE_LOCK_SCRIPT, List.of(lockKey), lockToken);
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
