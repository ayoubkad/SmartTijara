package com.smarttijara.product;

import com.smarttijara.ai.AiModels;
import com.smarttijara.ai.AiFailureDiagnostics;
import com.smarttijara.ai.AiServiceClient;
import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Slf4j
@Component
@RequiredArgsConstructor
public class ProductAiIngestionListener {

    private final AiServiceClient aiServiceClient;
    private final ProductIngestionStatusService statusService;  // injected — see Patch 7
    private final ProductAiIngestionMetrics metrics;

    @Async("ingestionExecutor")
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onProductCreated(ProductCreatedEvent event) {
        long startedAtNanos = System.nanoTime();
        metrics.requested(1);
        int acknowledged = 0;
        try {
            AiModels.IngestRequest request = ProductAiIngestionPayload.request(event);
            ProductAiIngestionPayload.requireSuccess(aiServiceClient.ingestProduct(request));
            statusService.markSuccess(event);
            acknowledged = 1;
            log.info("product_ai_ingested sellerId={} productId={}",
                    event.sellerId(), event.productId());
        } catch (Exception exception) {
            statusService.markFailed(event, exception);
            log.error("product_ai_ingestion_failed sellerId={} productId={} {}",
                    event.sellerId(), event.productId(), AiFailureDiagnostics.describe(exception).safeSummary());
        } finally {
            metrics.completed(1, acknowledged, false, startedAtNanos);
        }
    }

    /**
     * Single fan-in handler for bulk CSV imports. Replaces what would otherwise
     * be N individual {@link ProductCreatedEvent}s on the executor queue. We
     * chunk to {@link #BATCH_CHUNK_SIZE} so a single HTTP body stays well under
     * Spring's request limits and matches the FastAPI-side batch cap.
     */
    private static final int BATCH_CHUNK_SIZE = 200;

    @Async("ingestionExecutor")
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onBulkIngestRequested(ProductBulkIngestRequestedEvent event) {
        List<ProductCreatedEvent> items = event.items();
        if (items == null || items.isEmpty()) {
            return;
        }
        log.info("bulk_ingest_received total={}", items.size());

        for (int from = 0; from < items.size(); from += BATCH_CHUNK_SIZE) {
            int to = Math.min(from + BATCH_CHUNK_SIZE, items.size());
            List<ProductCreatedEvent> chunk = items.subList(from, to);
            long startedAtNanos = System.nanoTime();
            metrics.requested(chunk.size());
            int acknowledged = 0;

            List<AiModels.IngestRequest> ingestItems = new ArrayList<>(chunk.size());
            for (ProductCreatedEvent ev : chunk) {
                ingestItems.add(ProductAiIngestionPayload.request(ev));
            }

            try {
                AiModels.BatchIngestResponse response = aiServiceClient.ingestProductBatch(
                        new AiModels.BatchIngestRequest(ingestItems));
                for (ProductCreatedEvent ev : chunk) {
                    if (ProductAiIngestionPayload.acknowledged(response, chunk, ev)) {
                        statusService.markSuccess(ev);
                        acknowledged++;
                    } else {
                        statusService.markFailed(ev, new IllegalStateException("AI batch ingestion was not acknowledged"));
                    }
                }
                log.info("bulk_ingest_chunk_completed size={} acknowledged={} window=[{},{})",
                        chunk.size(), acknowledged, from, to);
            } catch (Exception ex) {
                // Reconciliation will retry these individually on its next pass
                // (status is left as PENDING/FAILED with error attached).
                for (ProductCreatedEvent ev : chunk) {
                    statusService.markFailed(ev, ex);
                }
                log.error("bulk_ingest_chunk_failed size={} window=[{},{}) {}",
                        chunk.size(), from, to, AiFailureDiagnostics.describe(ex).safeSummary());
            } finally {
                metrics.completed(chunk.size(), acknowledged, false, startedAtNanos);
            }
        }
    }

    @Async("ingestionExecutor")
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onProductDeleted(ProductDeletedEvent event) {
        try {
            aiServiceClient.deleteProduct(event.sellerId(), event.productId().toString());
            log.info("product_ai_deleted sellerId={} productId={}",
                    event.sellerId(), event.productId());
        } catch (Exception exception) {
            log.error("product_ai_delete_failed sellerId={} productId={} {}",
                    event.sellerId(), event.productId(), AiFailureDiagnostics.describe(exception).safeSummary());
        }
    }

}
