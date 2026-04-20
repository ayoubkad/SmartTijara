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

    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onProductCreated(ProductCreatedEvent event) {
        Product product = event.product();

        try {
            String content = "%s | %s | %s".formatted(
                    safeText(product.getName()),
                    safeText(product.getCategory()),
                    safeText(product.getDescription())
            ).trim();

            AiModels.IngestRequest request = new AiModels.IngestRequest(
                    product.getSellerId(),
                    product.getId().toString(),
                    content,
                    Map.of(
                            "price", product.getPrice(),
                            "category", product.getCategory()
                    )
            );
            aiServiceClient.ingestProduct(request);

            log.info(
                    "product_ai_ingested sellerId={} productId={}",
                    product.getSellerId(),
                    product.getId()
            );
        } catch (Exception exception) {
            log.error(
                    "Failed to ingest product to AI sellerId={} productId={}",
                    product.getSellerId(),
                    product.getId(),
                    exception
            );
        }
    }

    private static String safeText(String value) {
        return StringUtils.hasText(value) ? value.trim() : "";
    }
}
