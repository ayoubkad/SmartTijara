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
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;

@Slf4j
@Configuration
@EnableAsync
@RequiredArgsConstructor
@EnableConfigurationProperties(AsyncProperties.class)
public class AsyncConfig implements AsyncConfigurer {

    private final AsyncProperties properties;
    private final MeterRegistry meterRegistry;

    /**
     * Dedicated pool for WhatsApp webhooks. Rejection is surfaced to the
     * controller/upstream retry path instead of executing untrusted webhook
     * work on a request thread during saturation.
     */
    @Bean(name = "webhookExecutor")
    public ThreadPoolTaskExecutor webhookExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(properties.webhook().corePoolSize());
        executor.setMaxPoolSize(properties.webhook().maxPoolSize());
        executor.setQueueCapacity(properties.webhook().queueCapacity());
        executor.setThreadNamePrefix("webhook-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(30);
        executor.setTaskDecorator(new MdcTaskDecorator());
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
        executor.setTaskDecorator(new MdcTaskDecorator());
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
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(props.awaitTerminationSeconds());
        executor.setTaskDecorator(new MdcTaskDecorator());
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
     * Java 21 Virtual Thread executor for non-blocking I/O operations (e.g. WhatsApp health check safety-net).
     */
    @Bean(name = "virtualThreadExecutor", destroyMethod = "close")
    public ExecutorService virtualThreadExecutor() {
        log.info("virtualThreadExecutor initialized with Java 21 virtual threads");
        return java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor();
    }

    /**
     * Runs durable debounce wake-ups outside the JDK common pool. The debouncer
     * coalesces these wake-ups to at most one scheduled task per conversation.
     */
    @Bean(name = "liveChatDebounceScheduler", destroyMethod = "shutdown")
    public ScheduledThreadPoolExecutor liveChatDebounceScheduler() {
        ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(
                4,
                Thread.ofPlatform().name("livechat-debounce-", 0).factory()
        );
        executor.setRemoveOnCancelPolicy(true);
        executor.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        executor.setContinueExistingPeriodicTasksAfterShutdownPolicy(false);
        ExecutorServiceMetrics.monitor(meterRegistry, executor, "livechat_debounce_scheduler");
        return executor;
    }

    /** Dedicated and lifecycle-managed fallback for unqualified {@code @Async} methods. */
    @Bean(name = "defaultAsyncExecutor")
    public ThreadPoolTaskExecutor defaultAsyncExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(properties.defaultCorePoolSize());
        executor.setMaxPoolSize(properties.defaultMaxPoolSize());
        executor.setQueueCapacity(properties.defaultQueueCapacity());
        executor.setThreadNamePrefix("default-async-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(30);
        executor.setTaskDecorator(new MdcTaskDecorator());
        executor.initialize();

        ExecutorServiceMetrics.monitor(
                meterRegistry,
                executor.getThreadPoolExecutor(),
                "default_async_executor"
        );
        return executor;
    }

    @Override
    public Executor getAsyncExecutor() {
        return defaultAsyncExecutor();
    }

    @Override
    public AsyncUncaughtExceptionHandler getAsyncUncaughtExceptionHandler() {
        return (Throwable ex, Method method, Object... params) ->
                log.error("Async exception in {}.{}() errorType={}",
                        method.getDeclaringClass().getSimpleName(),
                        method.getName(),
                        ex.getClass().getSimpleName());
    }
}
