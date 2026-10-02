package com.smarttijara.auth;

import com.smarttijara.auth.AuthDTOs.WhatsAppProvisioningStatus;
import com.smarttijara.auth.EvolutionOnboardingClient.InstanceConnectionState;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.ThreadLocalRandom;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Safety-net health-check job for active WhatsApp sessions.
 * Webhook (connection.update) is the primary real-time detection source.
 * This job runs periodically (every 15 min by default) with bounded virtual-thread
 * I/O to detect silent session drops without overwhelming Evolution API.
 */
@Slf4j
@Component
public class WhatsAppHealthCheckJob {

    private final SellerRepository sellerRepository;
    private final EvolutionOnboardingClient evolutionOnboardingClient;
    private final SellerPersistenceService sellerPersistenceService;
    private final WhatsAppHealthCheckRunLock runLock;
    private final WhatsAppHealthCheckProperties properties;
    private final Executor virtualThreadExecutor;
    private final Counter runsCounter;
    private final Counter stateChangesCounter;
    private final Counter errorsCounter;
    private final Timer durationTimer;

    public WhatsAppHealthCheckJob(
            SellerRepository sellerRepository,
            EvolutionOnboardingClient evolutionOnboardingClient,
            SellerPersistenceService sellerPersistenceService,
            WhatsAppHealthCheckRunLock runLock,
            WhatsAppHealthCheckProperties properties,
            @Qualifier("virtualThreadExecutor") Executor virtualThreadExecutor,
            MeterRegistry meterRegistry
    ) {
        this.sellerRepository = sellerRepository;
        this.evolutionOnboardingClient = evolutionOnboardingClient;
        this.sellerPersistenceService = sellerPersistenceService;
        this.runLock = runLock;
        this.properties = properties;
        this.virtualThreadExecutor = virtualThreadExecutor;
        this.runsCounter = meterRegistry.counter("smarttijara_healthcheck_runs_total");
        this.stateChangesCounter = meterRegistry.counter("smarttijara_healthcheck_state_changes_total");
        this.errorsCounter = meterRegistry.counter("smarttijara_healthcheck_errors_total");
        this.durationTimer = meterRegistry.timer("smarttijara_healthcheck_duration_seconds");
    }

    @Scheduled(cron = "${smarttijara.healthcheck.cron:0 */15 * * * *}")
    public void runHealthCheckSafetyNet() {
        Optional<String> lease = acquireRunLease();
        if (lease.isEmpty()) {
            return;
        }

        runsCounter.increment();
        long startNano = System.nanoTime();
        try {
            int checked = checkReadySellers();
            if (checked == 0) {
                log.debug("WhatsApp health-check safety-net: no READY sellers found.");
                return;
            }

            log.info("Completed WhatsApp health-check safety-net for {} READY sellers", checked);
        } catch (Exception ex) {
            errorsCounter.increment();
            log.error("Error during WhatsApp health-check safety-net execution errorType={}", ex.getClass().getSimpleName());
        } finally {
            durationTimer.record(System.nanoTime() - startNano, java.util.concurrent.TimeUnit.NANOSECONDS);
            releaseRunLease(lease.get());
        }
    }

    private Optional<String> acquireRunLease() {
        try {
            return runLock.tryAcquire(properties.lockAtMostFor());
        } catch (RuntimeException exception) {
            errorsCounter.increment();
            // Fail closed: without the distributed lease, every gateway replica
            // could run the same expensive scan and overload Evolution API.
            log.error("WhatsApp health-check safety-net skipped because its Redis lease is unavailable errorType={}", exception.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    private void releaseRunLease(String token) {
        try {
            runLock.release(token);
        } catch (RuntimeException exception) {
            errorsCounter.increment();
            // The expiry remains a safe recovery path if the explicit release fails.
            log.warn("Failed to release WhatsApp health-check Redis lease errorType={}", exception.getClass().getSimpleName());
        }
    }

    private int checkReadySellers() {
        UUID afterId = null;
        int checked = 0;
        int pageSize = Math.min(properties.batchSize(), properties.maxSellersPerRun());

        while (checked < properties.maxSellersPerRun()) {
            int remaining = properties.maxSellersPerRun() - checked;
            List<WhatsAppConnectionTarget> targets = sellerRepository.findWhatsAppConnectionTargets(
                    WhatsAppProvisioningStatus.READY,
                    afterId,
                    PageRequest.of(0, Math.min(pageSize, remaining))
            );
            if (targets.isEmpty()) {
                break;
            }

            checkBatch(targets);
            checked += targets.size();
            afterId = targets.getLast().sellerId();

            if (targets.size() < Math.min(pageSize, remaining)) {
                break;
            }
        }
        return checked;
    }

    private void checkBatch(List<WhatsAppConnectionTarget> targets) {
        int maxConcurrentChecks = Math.min(properties.maxConcurrentChecks(), targets.size());
        for (int start = 0; start < targets.size(); start += maxConcurrentChecks) {
            int end = Math.min(start + maxConcurrentChecks, targets.size());
            List<CompletableFuture<Void>> futures = new ArrayList<>(end - start);
            for (WhatsAppConnectionTarget target : targets.subList(start, end)) {
                futures.add(CompletableFuture.runAsync(() -> checkSellerConnection(target), virtualThreadExecutor));
            }
            CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).join();
        }
    }

    private void checkSellerConnection(WhatsAppConnectionTarget target) {
        String instanceName = target.instanceName();
        if (!StringUtils.hasText(instanceName)) {
            return;
        }

        try {
            applyJitter(properties.maxJitter());

            InstanceConnectionState connectionState = evolutionOnboardingClient.getInstanceConnectionState(instanceName);
            if (connectionState == InstanceConnectionState.DISCONNECTED) {
                log.warn("Health check safety-net detected closed session for sellerId={} instance={}",
                        target.sellerId(), instanceName);
                boolean updated = sellerPersistenceService.markSellerDisconnected(target.sellerId());
                if (updated) {
                    stateChangesCounter.increment();
                }
            } else if (connectionState == InstanceConnectionState.UNKNOWN) {
                // A timeout, 5xx, or unknown response must never sign a seller out.
                errorsCounter.increment();
                log.debug("Health check returned no authoritative state for sellerId={} instance={}",
                        target.sellerId(), instanceName);
            }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        } catch (Exception ex) {
            errorsCounter.increment();
            log.warn("Health check failed for sellerId={} instance={} errorType={}",
                    target.sellerId(), instanceName, ex.getClass().getSimpleName());
        }
    }

    private static void applyJitter(Duration maxJitter) throws InterruptedException {
        long maxJitterMillis = maxJitter.toMillis();
        if (maxJitterMillis > 0) {
            Thread.sleep(ThreadLocalRandom.current().nextLong(maxJitterMillis + 1));
        }
    }
}
