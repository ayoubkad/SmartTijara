package com.smarttijara.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

// تأكد بلي الـ Prefix مطابق لداكشي اللي فـ application.yml
@ConfigurationProperties(prefix = "smarttijara.evolution.async")
public record AsyncProperties(
        // الخصائص ديال الـ Executor الافتراضي (الـ Default)
        int defaultCorePoolSize,
        int defaultMaxPoolSize,
        int defaultQueueCapacity,
        boolean useVirtualThreads,

        // الخصائص ديال الـ Webhook
        WebhookProps webhook,

        // الخصائص ديال الـ AI
        AiCallProps aiCall
) {
    public record WebhookProps(
            int corePoolSize,
            int maxPoolSize,
            int queueCapacity
    ) {}

    public record AiCallProps(
            int corePoolSize,
            int maxPoolSize,
            int queueCapacity
    ) {}
}