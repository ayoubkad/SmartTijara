package com.smarttijara.product;

import com.smarttijara.ai.AiModels;
import com.smarttijara.ai.AiFailureDiagnostics;
import com.smarttijara.ai.AiServiceClient;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Repairs failed ingestion and missing/outdated embedding rows. After ten
 * unsuccessful attempts, retries slow down to hourly rather than stopping.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ProductIngestionReconciliationJob {

    private static final Duration MIN_BACKOFF_BETWEEN_ATTEMPTS = Duration.ofMinutes(2);
    private static final int BATCH_SIZE = 50;
    private static final int MAX_ATTEMPTS = 10;
    private static final Duration SLOW_BACKOFF_AFTER_RETRY_CAP = Duration.ofHours(1);

    private final ProductRepository productRepository;
    private final AiServiceClient aiServiceClient;
    private final ProductIngestionStatusService statusService;
    private final Clock clock;
    private final ProductAiIngestionMetrics metrics;

    @Scheduled(fixedDelayString = "PT5M", initialDelayString = "PT1M")
    public void reconcile() {
        var cutoff = clock.instant().minus(MIN_BACKOFF_BETWEEN_ATTEMPTS);
        List<Product> stale = productRepository.findRecoverableIngestions(
                cutoff,
                clock.instant().minus(SLOW_BACKOFF_AFTER_RETRY_CAP),
                MAX_ATTEMPTS,
                metrics.embeddingModelVersion(),
                PageRequest.of(0, BATCH_SIZE));

        if (stale.isEmpty()) {
            return;
        }

        log.info("Reconciliation found {} stale AI ingestions", stale.size());

        // Try a single batched call first — much cheaper on the embedder.
        List<AiModels.IngestRequest> items = new ArrayList<>(stale.size());
        List<ProductCreatedEvent> snapshots = stale.stream().map(ProductCreatedEvent::fromEntity).toList();
        for (ProductCreatedEvent snapshot : snapshots) {
            items.add(ProductAiIngestionPayload.request(snapshot));
        }

        long startedAtNanos = System.nanoTime();
        metrics.requested(snapshots.size());
        int batchSucceeded = 0;
        try {
            AiModels.BatchIngestResponse response = aiServiceClient.ingestProductBatch(new AiModels.BatchIngestRequest(items));
            for (ProductCreatedEvent snapshot : snapshots) {
                if (ProductAiIngestionPayload.acknowledged(response, snapshots, snapshot)) {
                    statusService.markSuccess(snapshot);
                    batchSucceeded++;
                } else {
                    statusService.markFailed(snapshot, new IllegalStateException("AI batch ingestion was not acknowledged"));
                }
            }
            log.info("Reconciliation batch complete via /ingest/batch succeeded={} failed={}",
                    batchSucceeded, snapshots.size() - batchSucceeded);
            return;
        } catch (Exception batchEx) {
            var failure = AiFailureDiagnostics.describe(batchEx);
            log.warn("reconciliation_batch_failed size={} {}", stale.size(), failure.safeSummary());
            if (java.util.Set.of("connection", "timeout", "transport", "circuit_open").contains(failure.kind())) {
                // An unavailable service cannot benefit from N individual retries.
                for (ProductCreatedEvent snapshot : snapshots) statusService.markFailed(snapshot, batchEx);
                return;
            }
        } finally {
            metrics.completed(snapshots.size(), batchSucceeded, true, startedAtNanos);
        }

        // Fallback: per-product so a single poison row cannot block the whole batch.
        int succeeded = 0;
        int failed = 0;
        for (ProductCreatedEvent product : snapshots) {
            long productStartedAtNanos = System.nanoTime();
            metrics.requested(1);
            int acknowledged = 0;
            try {
                ProductAiIngestionPayload.requireSuccess(aiServiceClient.ingestProduct(ProductAiIngestionPayload.request(product)));
                statusService.markSuccess(product);
                succeeded++;
                acknowledged = 1;
            } catch (Exception ex) {
                statusService.markFailed(product, ex);
                failed++;
                log.warn("reconciliation_product_failed productId={} {}", product.productId(),
                        AiFailureDiagnostics.describe(ex).safeSummary());
            } finally {
                metrics.completed(1, acknowledged, true, productStartedAtNanos);
            }
        }

        log.info("Reconciliation per-product fallback complete: succeeded={} failed={}", succeeded, failed);
    }

}
