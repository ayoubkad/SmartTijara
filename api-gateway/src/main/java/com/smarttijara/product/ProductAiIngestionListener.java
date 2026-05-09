package com.smarttijara.product;

import com.smarttijara.ai.AiModels;
import com.smarttijara.ai.AiServiceClient;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.util.StringUtils;

@Slf4j
@Component
@RequiredArgsConstructor
public class ProductAiIngestionListener {

    private final AiServiceClient aiServiceClient;
    private final ProductIngestionStatusService statusService;  // injected — see Patch 7

    @Async("ingestionExecutor")
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onProductCreated(ProductCreatedEvent event) {
        try {
            String content = "%s | %s | %s".formatted(
                    safeText(event.name()),
                    safeText(event.category()),
                    safeText(event.description())
            ).trim();

            // Store price as plain string to avoid JSON-number precision drift in Chroma metadata
            AiModels.IngestRequest request = new AiModels.IngestRequest(
                    event.sellerId(),
                    event.productId().toString(),
                    content,
                    Map.of(
                            "price", event.price().toPlainString(),
                            "currency", "MAD",
                            "category", event.category()
                    )
            );
            aiServiceClient.ingestProduct(request);

            statusService.markSuccess(event.productId());
            log.info("product_ai_ingested sellerId={} productId={}",
                    event.sellerId(), event.productId());
        } catch (Exception exception) {
            statusService.markFailed(event.productId(), exception);
            log.error("Failed to ingest product to AI sellerId={} productId={}",
                    event.sellerId(), event.productId(), exception);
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

            List<AiModels.IngestRequest> ingestItems = new ArrayList<>(chunk.size());
            for (ProductCreatedEvent ev : chunk) {
                ingestItems.add(toIngestRequest(ev));
            }

            try {
                aiServiceClient.ingestProductBatch(new AiModels.BatchIngestRequest(ingestItems));
                for (ProductCreatedEvent ev : chunk) {
                    statusService.markSuccess(ev.productId());
                }
                log.info("bulk_ingest_chunk_ok size={} window=[{},{})",
                        chunk.size(), from, to);
            } catch (Exception ex) {
                // Reconciliation will retry these individually on its next pass
                // (status is left as PENDING/FAILED with error attached).
                for (ProductCreatedEvent ev : chunk) {
                    statusService.markFailed(ev.productId(), ex);
                }
                log.error("bulk_ingest_chunk_failed size={} window=[{},{}) — reconciliation will retry",
                        chunk.size(), from, to, ex);
            }
        }
    }

    private AiModels.IngestRequest toIngestRequest(ProductCreatedEvent event) {
        String content = "%s | %s | %s".formatted(
                safeText(event.name()),
                safeText(event.category()),
                safeText(event.description())
        ).trim();
        return new AiModels.IngestRequest(
                event.sellerId(),
                event.productId().toString(),
                content,
                Map.of(
                        "price", event.price().toPlainString(),
                        "currency", "MAD",
                        "category", event.category()
                )
        );
    }

    @Async("ingestionExecutor")
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onProductDeleted(ProductDeletedEvent event) {
        try {
            aiServiceClient.deleteProduct(event.sellerId(), event.productId().toString());
            log.info("product_ai_deleted sellerId={} productId={}",
                    event.sellerId(), event.productId());
        } catch (Exception exception) {
            log.error("Failed to delete product from AI sellerId={} productId={}",
                    event.sellerId(), event.productId(), exception);
        }
    }

    private static String safeText(String value) {
        return StringUtils.hasText(value) ? value.trim() : "";
    }
}
