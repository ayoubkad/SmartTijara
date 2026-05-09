package com.smarttijara.product;

import com.smarttijara.ai.AiModels;
import com.smarttijara.ai.AiServiceClient;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Periodically retries AI ingestion for products whose status is not SUCCESS.
 * Caps retries per product via maxAttempts; ops can manually reset
 * ai_ingestion_attempts to retry beyond the cap (e.g. after fixing AI service).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ProductIngestionReconciliationJob {

    private static final Duration MIN_BACKOFF_BETWEEN_ATTEMPTS = Duration.ofMinutes(2);
    private static final int BATCH_SIZE = 50;
    private static final int MAX_ATTEMPTS = 10;

    private final ProductRepository productRepository;
    private final AiServiceClient aiServiceClient;
    private final ProductIngestionStatusService statusService;
    private final Clock clock;

    @Scheduled(fixedDelayString = "PT5M", initialDelayString = "PT1M")
    public void reconcile() {
        var cutoff = clock.instant().minus(MIN_BACKOFF_BETWEEN_ATTEMPTS);
        List<Product> stale = productRepository.findStaleIngestions(
                Product.AiIngestionStatus.SUCCESS,
                cutoff,
                MAX_ATTEMPTS,
                PageRequest.of(0, BATCH_SIZE));

        if (stale.isEmpty()) {
            return;
        }

        log.info("Reconciliation found {} stale AI ingestions", stale.size());

        // Try a single batched call first — much cheaper on the embedder.
        List<AiModels.IngestRequest> items = new ArrayList<>(stale.size());
        for (Product p : stale) {
            items.add(buildRequest(p));
        }

        try {
            aiServiceClient.ingestProductBatch(new AiModels.BatchIngestRequest(items));
            for (Product p : stale) {
                statusService.markSuccess(p.getId());
            }
            log.info("Reconciliation batch complete via /ingest/batch succeeded={}", stale.size());
            return;
        } catch (Exception batchEx) {
            log.warn("Reconciliation batch call failed (size={}), falling back to per-product retries: {}",
                    stale.size(), batchEx.toString());
        }

        // Fallback: per-product so a single poison row cannot block the whole batch.
        int succeeded = 0;
        int failed = 0;
        for (Product product : stale) {
            try {
                aiServiceClient.ingestProduct(buildRequest(product));
                statusService.markSuccess(product.getId());
                succeeded++;
            } catch (Exception ex) {
                statusService.markFailed(product.getId(), ex);
                failed++;
                log.warn("Reconciliation re-ingest failed productId={} attempts={}",
                        product.getId(), product.getAiIngestionAttempts() + 1, ex);
            }
        }

        log.info("Reconciliation per-product fallback complete: succeeded={} failed={}", succeeded, failed);
    }

    private AiModels.IngestRequest buildRequest(Product product) {
        String content = "%s | %s | %s".formatted(
                safeText(product.getName()),
                safeText(product.getCategory()),
                safeText(product.getDescription())
        ).trim();
        return new AiModels.IngestRequest(
                product.getSellerId(),
                product.getId().toString(),
                content,
                Map.of(
                        "price", product.getPrice().toPlainString(),
                        "currency", "MAD",
                        "category", product.getCategory()
                )
        );
    }

    private static String safeText(String value) {
        return StringUtils.hasText(value) ? value.trim() : "";
    }
}
