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
        AiCallProps aiCall,

        // Pool dédié pour l'ingestion AI post-commit (séparé des webhooks).
        IngestionProps ingestion,

        // Best-effort WhatsApp alerts after AI safety-net escalation.
        EscalationNotificationProps escalationNotification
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

    public record IngestionProps(
            int corePoolSize,
            int maxPoolSize,
            int queueCapacity
    ) {}

    public record EscalationNotificationProps(
            int corePoolSize,
            int maxPoolSize,
            int queueCapacity,
            int awaitTerminationSeconds
    ) {}
}