package com.smarttijara.notification;

import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

@Slf4j
@Service
public class SmsNotificationService {

    @Async("webhookExecutor")
    public void sendFallbackSms(String phone, String message) {
        if (!StringUtils.hasText(phone) || !StringUtils.hasText(message)) {
            log.warn("Skipping fallback SMS because payload is missing.");
            return;
        }

        if (log.isDebugEnabled()) {
            log.debug("Dispatching fallback SMS notification.");
        }
        // TODO: integrate SMS provider.
    }
}
