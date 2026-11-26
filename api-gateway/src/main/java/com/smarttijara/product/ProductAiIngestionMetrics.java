package com.smarttijara.product;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Bounded, tenant-free metrics. Actual embedding rows determine index coverage. */
@Component
@Slf4j
public class ProductAiIngestionMetrics {
    private final Counter requested;
    private final Counter acknowledged;
    private final Counter failed;
    private final Counter reconciliationSuccess;
    private final Counter reconciliationFailed;
    private final Timer eventLatency;
    private final Timer reconciliationLatency;
    private final NamedParameterJdbcTemplate jdbc;
    private final String embeddingModelVersion;
    private final AtomicReference<IndexCounts> counts = new AtomicReference<>(IndexCounts.unavailable());

    public ProductAiIngestionMetrics(MeterRegistry registry, NamedParameterJdbcTemplate jdbc,
            @Value("${smarttijara.ai-service.embedding-model-version:multilingual-e5-base-v1}") String embeddingModelVersion) {
        this.jdbc = jdbc;
        this.embeddingModelVersion = embeddingModelVersion;
        requested = registry.counter("product.ai.ingestion.requested");
        acknowledged = registry.counter("product.ai.ingestion.acknowledged");
        failed = registry.counter("product.ai.ingestion.failed");
        reconciliationSuccess = registry.counter("product.ai.reconciliation.success");
        reconciliationFailed = registry.counter("product.ai.reconciliation.failed");
        eventLatency = registry.timer("product.ai.ingestion.latency", "source", "event");
        reconciliationLatency = registry.timer("product.ai.ingestion.latency", "source", "reconciliation");
        Gauge.builder("product.ai.ingestion.pending", counts, value -> value.get().pending()).register(registry);
        Gauge.builder("product.ai.ingestion.failed.products", counts, value -> value.get().failed()).register(registry);
        Gauge.builder("product.ai.ingestion.indexed", counts, value -> value.get().indexed()).register(registry);
        Gauge.builder("product.ai.ingestion.missing", counts, value -> value.get().missing()).register(registry);
        Gauge.builder("product.ai.catalog.indexing.degraded", counts, value -> value.get().degraded()).register(registry);
        Gauge.builder("product.ai.catalog.metrics.available", counts, value -> value.get().available()).register(registry);
    }

    String embeddingModelVersion() { return embeddingModelVersion; }
    void requested(int size) { requested.increment(size); }

    void completed(int size, int accepted, boolean reconciliation, long startedAtNanos) {
        acknowledged.increment(accepted);
        failed.increment(size - accepted);
        if (reconciliation) {
            reconciliationSuccess.increment(accepted);
            reconciliationFailed.increment(size - accepted);
        }
        (reconciliation ? reconciliationLatency : eventLatency)
                .record(System.nanoTime() - startedAtNanos, TimeUnit.NANOSECONDS);
    }

    @Scheduled(fixedDelayString = "PT30S", initialDelayString = "PT5S")
    public void refreshIndexCounts() {
        try {
            Map<String, Object> result = jdbc.queryForMap("""
                    SELECT count(*) FILTER (WHERE p.ai_ingestion_status = 'PENDING') AS pending,
                           count(*) FILTER (WHERE p.ai_ingestion_status = 'FAILED') AS failed,
                           count(e.product_id) AS indexed,
                           count(*) - count(e.product_id) AS missing
                    FROM products p
                    LEFT JOIN product_embeddings e ON
                    """ + ProductIndexConsistencySql.CURRENT_EMBEDDING,
                    Map.of("embeddingModelVersion", embeddingModelVersion));
            double pending = ((Number) result.get("pending")).doubleValue();
            double failedCount = ((Number) result.get("failed")).doubleValue();
            double indexed = ((Number) result.get("indexed")).doubleValue();
            double missing = ((Number) result.get("missing")).doubleValue();
            counts.set(new IndexCounts(pending, failedCount, indexed, missing,
                    pending + failedCount + missing > 0 ? 1 : 0, 1));
        } catch (RuntimeException failure) {
            counts.set(IndexCounts.unavailable());
            log.warn("product_ai_index_metrics_unavailable error_type={}", failure.getClass().getSimpleName());
        }
    }

    private record IndexCounts(double pending, double failed, double indexed, double missing,
                               double degraded, double available) {
        static IndexCounts unavailable() {
            return new IndexCounts(Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN, 0);
        }
    }
}
