package com.smarttijara.config;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.boot.actuate.health.Status;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;

import java.util.concurrent.Executor;
import java.util.concurrent.ThreadPoolExecutor;

@Component
@RequiredArgsConstructor
public class AsyncExecutorHealthIndicator implements HealthIndicator {

    @Qualifier("webhookExecutor")
    private final Executor webhookExecutor;

    @Qualifier("aiCallExecutor")
    private final Executor aiCallExecutor;

    @Qualifier("escalationNotificationExecutor")
    private final Executor escalationNotificationExecutor;

    @Override
    public Health health() {
        Health webhook = checkExecutor("webhook", webhookExecutor).build();
        Health aiCall = checkExecutor("ai-call", aiCallExecutor).build();
        Health escalation = checkExecutor("escalation-notification", escalationNotificationExecutor).build();

        Status overallStatus = determineOverallStatus(
                webhook.getStatus(),
                determineOverallStatus(aiCall.getStatus(), escalation.getStatus())
        );

        return Health.status(overallStatus)
                .withDetail("webhookExecutor", webhook.getDetails())
                .withDetail("aiCallExecutor", aiCall.getDetails())
                .withDetail("escalationNotificationExecutor", escalation.getDetails())
                .build();
    }

    private Health.Builder checkExecutor(String name, Executor executor) {
        ThreadPoolExecutor threadPoolExecutor = resolveThreadPool(executor);
        if (threadPoolExecutor == null) {
            return Health.unknown().withDetail(name, "Not a ThreadPoolExecutor");
        }

        if (threadPoolExecutor.isShutdown() || threadPoolExecutor.isTerminated()) {
            return Health.down().withDetail(name, "Executor is shutdown or terminated");
        }

        int queueSize = threadPoolExecutor.getQueue().size();
        int queueCapacity = queueSize + threadPoolExecutor.getQueue().remainingCapacity();
        double usage = queueCapacity > 0 ? (double) queueSize / queueCapacity : 0.0;

        Health.Builder builder;
        if (usage > 0.95) {
            builder = Health.down();
        } else if (usage > 0.80) {
            builder = Health.status("DEGRADED");
        } else {
            builder = Health.up();
        }

        return builder
                .withDetail("queueSize", queueSize)
                .withDetail("queueCapacity", queueCapacity)
                .withDetail("usage", String.format("%.2f%%", usage * 100))
                .withDetail("activeThreads", threadPoolExecutor.getActiveCount())
                .withDetail("poolSize", threadPoolExecutor.getPoolSize());
    }

    private static ThreadPoolExecutor resolveThreadPool(Executor executor) {
        if (executor instanceof ThreadPoolExecutor threadPoolExecutor) {
            return threadPoolExecutor;
        }
        if (executor instanceof ThreadPoolTaskExecutor taskExecutor) {
            return taskExecutor.getThreadPoolExecutor();
        }
        return null;
    }

    private Status determineOverallStatus(Status s1, Status s2) {
        if (s1.equals(Status.DOWN) || s2.equals(Status.DOWN)) {
            return Status.DOWN;
        }
        if (s1.getCode().equals("DEGRADED") || s2.getCode().equals("DEGRADED")) {
            return new Status("DEGRADED");
        }
        return Status.UP;
    }
}
