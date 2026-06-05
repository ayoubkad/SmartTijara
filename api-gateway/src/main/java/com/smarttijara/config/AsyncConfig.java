package com.smarttijara.config;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.jvm.ExecutorServiceMetrics;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.aop.interceptor.AsyncUncaughtExceptionHandler;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.AsyncConfigurer;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.concurrent.Executor;
import java.util.concurrent.ThreadPoolExecutor;

@Slf4j
@Configuration
@EnableAsync
@RequiredArgsConstructor
@EnableConfigurationProperties(AsyncProperties.class)
public class AsyncConfig implements AsyncConfigurer {

    private final AsyncProperties properties;
    private final MeterRegistry meterRegistry;

    // ✅ Dedicated pool for WhatsApp webhooks.
    // Uses CallerRunsPolicy as a last resort because webhook arrival is unpredictable,
    // but the low maxPoolSize prevents complete system saturation.
    @Bean(name = "webhookExecutor")
    public ThreadPoolTaskExecutor webhookExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(properties.webhook().corePoolSize());
        executor.setMaxPoolSize(properties.webhook().maxPoolSize());
        executor.setQueueCapacity(properties.webhook().queueCapacity());
        executor.setThreadNamePrefix("webhook-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(30);
        executor.initialize();

        // ✅ FIX: monitor() after initialize()
        ExecutorServiceMetrics.monitor(
                meterRegistry,
                executor.getThreadPoolExecutor(),
                "webhook_executor"
        );

        log.info("webhookExecutor initialized: core={} max={} queue={}",
                properties.webhook().corePoolSize(),
                properties.webhook().maxPoolSize(),
                properties.webhook().queueCapacity()
        );

        return executor;
    }

    @Bean(name = "aiCallExecutor")
    public ThreadPoolTaskExecutor aiCallExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(properties.aiCall().corePoolSize());
        executor.setMaxPoolSize(properties.aiCall().maxPoolSize());
        executor.setQueueCapacity(properties.aiCall().queueCapacity());
        executor.setThreadNamePrefix("ai-call-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(60);
        executor.setTaskDecorator(new MdcTaskDecorator());
        executor.initialize();

        ExecutorServiceMetrics.monitor(
                meterRegistry,
                executor.getThreadPoolExecutor(),
                "ai_call_executor"
        );

        log.info("aiCallExecutor initialized: core={} max={} queue={}",
                properties.aiCall().corePoolSize(),
                properties.aiCall().maxPoolSize(),
                properties.aiCall().queueCapacity()
        );

        return executor;
    }

    /**
     * Dedicated pool for AFTER_COMMIT product ingestion fan-out. Separating this
     * from {@link #webhookExecutor()} prevents a CSV bulk import from starving
     * live WhatsApp webhook processing. We use AbortPolicy so failed dispatches
     * surface immediately and let the reconciliation job pick them up later via
     * the {@code ai_ingestion_status} column.
     */
    @Bean(name = "ingestionExecutor")
    public ThreadPoolTaskExecutor ingestionExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(properties.ingestion().corePoolSize());
        executor.setMaxPoolSize(properties.ingestion().maxPoolSize());
        executor.setQueueCapacity(properties.ingestion().queueCapacity());
        executor.setThreadNamePrefix("ingest-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(30);
        executor.initialize();

        ExecutorServiceMetrics.monitor(
                meterRegistry,
                executor.getThreadPoolExecutor(),
                "ingestion_executor"
        );

        log.info("ingestionExecutor initialized: core={} max={} queue={}",
                properties.ingestion().corePoolSize(),
                properties.ingestion().maxPoolSize(),
                properties.ingestion().queueCapacity()
        );

        return executor;
    }

    /**
     * Best-effort WhatsApp alerts after AI safety-net escalation. Isolated from webhook/AI pools
     * so a burst of escalations cannot starve live message processing.
     */
    @Bean(name = "escalationNotificationExecutor")
    public ThreadPoolTaskExecutor escalationNotificationExecutor() {
        AsyncProperties.EscalationNotificationProps props = properties.escalationNotification();
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(props.corePoolSize());
        executor.setMaxPoolSize(props.maxPoolSize());
        executor.setQueueCapacity(props.queueCapacity());
        executor.setThreadNamePrefix("escalation-notify-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(props.awaitTerminationSeconds());
        executor.initialize();

        ExecutorServiceMetrics.monitor(
                meterRegistry,
                executor.getThreadPoolExecutor(),
                "escalation_notification_executor"
        );

        log.info("escalationNotificationExecutor initialized: core={} max={} queue={} awaitTermination={}s",
                props.corePoolSize(),
                props.maxPoolSize(),
                props.queueCapacity(),
                props.awaitTerminationSeconds());
        return executor;
    }

    /**
     * Dedicated pool for @Async methods without a qualifier.
     * Uses AbortPolicy to avoid strangling Tomcat threads (Bomb 1 fix).
     * This overrides the default AsyncConfigurer executor.
     */
    @Override
    public Executor getAsyncExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(properties.defaultCorePoolSize());
        executor.setMaxPoolSize(properties.defaultMaxPoolSize());
        executor.setQueueCapacity(properties.defaultQueueCapacity());
        executor.setThreadNamePrefix("default-async-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.initialize();
        return executor;
    }

    @Override
    public AsyncUncaughtExceptionHandler getAsyncUncaughtExceptionHandler() {
        return (Throwable ex, Method method, Object... params) ->
                log.error("Async exception in {}.{}() params={} error={}",
                        method.getDeclaringClass().getSimpleName(),
                        method.getName(),
                        Arrays.toString(params),
                        ex.getMessage(),
                        ex
                );
    }
}