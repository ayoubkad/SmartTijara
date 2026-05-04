package com.smarttijara.product;

import com.smarttijara.ai.AiModels;
import com.smarttijara.ai.AiServiceClient;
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

    @Async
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

    @Async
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
