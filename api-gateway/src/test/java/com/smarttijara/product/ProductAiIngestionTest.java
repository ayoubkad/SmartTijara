package com.smarttijara.product;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.smarttijara.ai.AiModels;
import com.smarttijara.ai.AiServiceClient;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ProductAiIngestionTest {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-10-03T00:00:00Z"), ZoneOffset.UTC);

    @Test
    void updatedSnapshotKeepsDocumentIdentityAndCurrentCatalogueFields() {
        Product product = product();
        ProductCreatedEvent original = ProductCreatedEvent.fromEntity(product);
        product.setName("Updated name");
        product.setDescription("Updated description");
        product.setCategory("Updated category");
        product.setPrice(new BigDecimal("19.25"));
        product.setStockQuantity(8);
        var updated = ProductAiIngestionPayload.request(ProductCreatedEvent.fromEntity(product));
        assertThat(updated.productId()).isEqualTo(original.productId().toString());
        assertThat(updated.sellerId()).isEqualTo(original.sellerId());
        assertThat(updated.content()).isEqualTo("Updated name | Updated category | Updated description");
        assertThat(updated.metadata()).containsEntry("price", "19.25").containsEntry("stock", 8)
                .containsEntry("category", "Updated category");
        assertThat(updated.metadata()).containsOnlyKeys("price", "currency", "category", "stock");
    }

    @Test
    void circuitFallbackErrorCannotAcknowledgeSuccessfulSingleIngestion() {
        AiServiceClient client = mock(AiServiceClient.class);
        ProductIngestionStatusService status = mock(ProductIngestionStatusService.class);
        ProductCreatedEvent snapshot = ProductCreatedEvent.fromEntity(product());
        when(client.ingestProduct(any())).thenReturn(new AiModels.IngestResponse("error", "unavailable", null));
        new ProductAiIngestionListener(client, status, metrics()).onProductCreated(snapshot);
        verify(status, never()).markSuccess(any(ProductCreatedEvent.class));
        verify(status).markFailed(eq(snapshot), any(IllegalStateException.class));
    }

    @Test
    void batchPartialResponseOnlyAcknowledgesProductsConfirmedByTheAiService() {
        AiServiceClient client = mock(AiServiceClient.class);
        ProductIngestionStatusService status = mock(ProductIngestionStatusService.class);
        var first = ProductCreatedEvent.fromEntity(product());
        var second = ProductCreatedEvent.fromEntity(product());
        when(client.ingestProductBatch(any())).thenReturn(
                new AiModels.BatchIngestResponse(1, 0, List.of(second.productId().toString())));
        new ProductAiIngestionListener(client, status, metrics()).onBulkIngestRequested(
                new ProductBulkIngestRequestedEvent(List.of(first, second)));
        verify(status).markSuccess(first);
        verify(status, never()).markSuccess(second);
        verify(status).markFailed(eq(second), any(IllegalStateException.class));
    }

    @Test
    void batchCircuitFallbackAndIncompleteAcknowledgementsRemainEligibleForRecovery() {
        var first = ProductCreatedEvent.fromEntity(product());
        var second = ProductCreatedEvent.fromEntity(product());
        var snapshots = List.of(first, second);
        assertThat(ProductAiIngestionPayload.acknowledged(
                new AiModels.BatchIngestResponse(0, 0, List.of(first.productId().toString(), second.productId().toString())), snapshots, first)).isFalse();
        assertThat(ProductAiIngestionPayload.acknowledged(
                new AiModels.BatchIngestResponse(1, 0, List.of()), snapshots, first)).isFalse();
        assertThat(ProductAiIngestionPayload.acknowledged(null, snapshots, first)).isFalse();
        assertThat(ProductAiIngestionPayload.acknowledged(
                new AiModels.BatchIngestResponse(2, 0, List.of()), snapshots, first)).isTrue();
    }

    @Test
    void oldSuccessRequeuesCurrentProductInsteadOfHidingOutOfOrderIndexing() {
        ProductRepository repo = mock(ProductRepository.class);
        Product product = product();
        var old = ProductCreatedEvent.fromEntity(product);
        product.setName("Current name");
        product.setAiIngestionStatus(Product.AiIngestionStatus.SUCCESS);
        product.setAiIngestionAttempts(3);
        when(repo.findByIdForUpdate(product.getId())).thenReturn(Optional.of(product));
        var status = new ProductIngestionStatusService(repo, CLOCK, new SimpleMeterRegistry());
        status.markSuccess(old);
        assertThat(product.getName()).isEqualTo("Current name");
        assertThat(product.getAiIngestionStatus()).isEqualTo(Product.AiIngestionStatus.PENDING);
        assertThat(product.getAiIngestionAttempts()).isZero();
        assertThat(product.getAiIngestionUpdatedAt()).isNull();
        status.markSuccess(ProductCreatedEvent.fromEntity(product));
        assertThat(product.getAiIngestionStatus()).isEqualTo(Product.AiIngestionStatus.SUCCESS);
        assertThat(product.getAiIngestionAttempts()).isEqualTo(1);
    }

    @Test
    void oldFailureCannotClobberSuccessfulCurrentVersion() {
        ProductRepository repo = mock(ProductRepository.class);
        Product product = product();
        var old = ProductCreatedEvent.fromEntity(product);
        product.setStockQuantity(19);
        product.setAiIngestionStatus(Product.AiIngestionStatus.SUCCESS);
        when(repo.findByIdForUpdate(product.getId())).thenReturn(Optional.of(product));
        new ProductIngestionStatusService(repo, CLOCK, new SimpleMeterRegistry())
                .markFailed(old, new IllegalStateException("old failure"));
        assertThat(product.getAiIngestionStatus()).isEqualTo(Product.AiIngestionStatus.SUCCESS);
        assertThat(product.getAiIngestionAttempts()).isZero();
        verify(repo, never()).save(any());
    }

    @Test
    void reconciliationUsesTheCurrentSnapshotAndTreatsErrorResponseAsFailure() {
        ProductRepository repo = mock(ProductRepository.class);
        AiServiceClient client = mock(AiServiceClient.class);
        ProductIngestionStatusService status = mock(ProductIngestionStatusService.class);
        Product product = product();
        when(repo.findRecoverableIngestions(any(), any(), anyInt(), any(), any())).thenReturn(List.of(product));
        when(client.ingestProductBatch(any())).thenThrow(new IllegalStateException("batch unavailable"));
        when(client.ingestProduct(any())).thenReturn(new AiModels.IngestResponse("error", "unavailable", null));
        new ProductIngestionReconciliationJob(repo, client, status, CLOCK, metrics()).reconcile();
        verify(status, never()).markSuccess(any(ProductCreatedEvent.class));
        verify(status).markFailed(eq(ProductCreatedEvent.fromEntity(product)), any(IllegalStateException.class));
        ArgumentCaptor<AiModels.IngestRequest> request = ArgumentCaptor.forClass(AiModels.IngestRequest.class);
        verify(client).ingestProduct(request.capture());
        assertThat(request.getValue().metadata()).containsEntry("stock", 4);
    }

    @Test
    void failureStateNeverStoresPrivateProviderBodiesOrRequestData() {
        ProductRepository repo = mock(ProductRepository.class);
        Product product = product();
        when(repo.findByIdForUpdate(product.getId())).thenReturn(Optional.of(product));
        new ProductIngestionStatusService(repo, CLOCK, new SimpleMeterRegistry())
                .markFailed(ProductCreatedEvent.fromEntity(product),
                        new IllegalStateException("private synthetic token and catalogue payload"));
        assertThat(product.getAiIngestionLastError()).contains("error_type=IllegalStateException")
                .doesNotContain("private", "token", "payload");
    }

    @Test
    void missingProductCannotIncrementPersistedSuccessOrFailureCounters() {
        ProductRepository repo = mock(ProductRepository.class);
        when(repo.findByIdForUpdate(any())).thenReturn(Optional.empty());
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        var status = new ProductIngestionStatusService(repo, CLOCK, registry);
        status.markSuccess(UUID.randomUUID());
        status.markFailed(UUID.randomUUID(), new IllegalStateException("synthetic"));
        assertThat(registry.get("smarttijara.ai.ingest.success").counter().count()).isZero();
        assertThat(registry.get("smarttijara.ai.ingest.failure").counter().count()).isZero();
    }

    private static ProductAiIngestionMetrics metrics() {
        return new ProductAiIngestionMetrics(new SimpleMeterRegistry(),
                mock(NamedParameterJdbcTemplate.class), "multilingual-e5-base-v1");
    }

    private static Product product() {
        Product product = new Product();
        product.setId(UUID.randomUUID());
        product.setSellerId(UUID.randomUUID());
        product.setName("Original");
        product.setDescription("Original description");
        product.setCategory("Original category");
        product.setPrice(new BigDecimal("12.50"));
        product.setStockQuantity(4);
        return product;
    }
}
