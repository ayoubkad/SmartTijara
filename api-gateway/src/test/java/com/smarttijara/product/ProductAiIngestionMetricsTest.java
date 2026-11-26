package com.smarttijara.product;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class ProductAiIngestionMetricsTest {
    @Test
    void unavailableMetricsNeverPretendTheCatalogIsEmptyOrHealthy() {
        var registry = new SimpleMeterRegistry();
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        var metrics = new ProductAiIngestionMetrics(registry, jdbc, "multilingual-e5-base-v1");
        assertThat(registry.get("product.ai.catalog.metrics.available").gauge().value()).isZero();
        assertThat(registry.get("product.ai.ingestion.indexed").gauge().value()).isNaN();
        when(jdbc.queryForMap(anyString(), anyMap())).thenThrow(new DataAccessResourceFailureException("private DSN"));
        metrics.refreshIndexCounts();
        assertThat(registry.get("product.ai.catalog.metrics.available").gauge().value()).isZero();
        assertThat(registry.get("product.ai.catalog.indexing.degraded").gauge().value()).isNaN();
    }

    @Test
    void missingVectorsExposeDegradationEvenWhenNoStatusIsPendingOrFailed() {
        var registry = new SimpleMeterRegistry();
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        var metrics = new ProductAiIngestionMetrics(registry, jdbc, "multilingual-e5-base-v1");
        when(jdbc.queryForMap(anyString(), anyMap())).thenReturn(
                Map.of("pending", 0L, "failed", 0L, "indexed", 0L, "missing", 7L));
        metrics.refreshIndexCounts();
        assertThat(registry.get("product.ai.ingestion.indexed").gauge().value()).isZero();
        assertThat(registry.get("product.ai.ingestion.missing").gauge().value()).isEqualTo(7);
        assertThat(registry.get("product.ai.catalog.indexing.degraded").gauge().value()).isEqualTo(1);
        assertThat(registry.get("product.ai.catalog.metrics.available").gauge().value()).isEqualTo(1);
    }

    @Test
    void requestedAcknowledgedAndFailedCountsPreservePartialBatchResults() {
        var registry = new SimpleMeterRegistry();
        var metrics = new ProductAiIngestionMetrics(registry, mock(NamedParameterJdbcTemplate.class), "model");
        metrics.requested(2);
        metrics.completed(2, 1, false, System.nanoTime());
        metrics.requested(3);
        metrics.completed(3, 2, true, System.nanoTime());
        assertThat(registry.get("product.ai.ingestion.requested").counter().count()).isEqualTo(5);
        assertThat(registry.get("product.ai.ingestion.acknowledged").counter().count()).isEqualTo(3);
        assertThat(registry.get("product.ai.ingestion.failed").counter().count()).isEqualTo(2);
        assertThat(registry.get("product.ai.reconciliation.success").counter().count()).isEqualTo(2);
        assertThat(registry.get("product.ai.reconciliation.failed").counter().count()).isEqualTo(1);
        assertThat(registry.get("product.ai.ingestion.latency").tag("source", "event").timer().count()).isEqualTo(1);
        assertThat(registry.get("product.ai.ingestion.latency").tag("source", "reconciliation").timer().count()).isEqualTo(1);
        assertThat(registry.getMeters()).allMatch(meter -> meter.getId().getTags().stream()
                .allMatch(tag -> tag.getKey().equals("source")));
    }
}
