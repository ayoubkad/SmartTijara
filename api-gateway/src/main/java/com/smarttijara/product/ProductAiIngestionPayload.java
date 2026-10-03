package com.smarttijara.product;

import com.smarttijara.ai.AiModels;
import java.util.List;
import java.util.Map;
import org.springframework.util.StringUtils;

/** Shared by after-commit catalogue ingestion and recovery. */
final class ProductAiIngestionPayload {
    private ProductAiIngestionPayload() { }

    static AiModels.IngestRequest request(ProductCreatedEvent event) {
        String content = "%s | %s | %s".formatted(
                safeText(event.name()), safeText(event.category()), safeText(event.description())).trim();
        return new AiModels.IngestRequest(event.sellerId(), event.productId().toString(), content,
                Map.of("price", event.price().toPlainString(), "currency", "MAD",
                        "category", safeText(event.category()), "stock", event.stockQuantity()));
    }

    static void requireSuccess(AiModels.IngestResponse response) {
        if (response == null || !"success".equalsIgnoreCase(response.status())) {
            throw new IllegalStateException("AI ingestion was not acknowledged");
        }
    }

    static boolean acknowledged(AiModels.BatchIngestResponse response,
                                List<ProductCreatedEvent> chunk, ProductCreatedEvent event) {
        if (response == null || response.ingested() < 0 || response.skippedUnchanged() < 0
                || response.failedProductIds() == null) {
            return false;
        }
        // A malformed/incomplete batch response cannot acknowledge any product.
        var failed = new java.util.HashSet<>(response.failedProductIds());
        var requested = chunk.stream().map(e -> e.productId().toString())
                .collect(java.util.stream.Collectors.toSet());
        if (!requested.containsAll(failed)
                || response.ingested() + response.skippedUnchanged() + failed.size() != chunk.size()) {
            return false;
        }
        return !failed.contains(event.productId().toString());
    }

    private static String safeText(String value) {
        return StringUtils.hasText(value) ? value.trim() : "";
    }
}
