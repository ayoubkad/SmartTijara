package com.smarttijara.product;

import static com.smarttijara.testsupport.PgVectorPostgresContainer.create;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.smarttijara.ai.AiModels;
import com.smarttijara.ai.AiServiceClient;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.data.domain.PageRequest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.ResourceAccessException;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Real PostgreSQL transactions and embeddings; an isolated AI stub acknowledges only after its write. */
@SpringBootTest
@Testcontainers
@ActiveProfiles("test")
class ProductAiReconciliationIntegrationTest {
    private static final String MODEL = "multilingual-e5-base-v1";
    private static final String VECTOR = "[" + String.join(",", Collections.nCopies(768, "0.01")) + "]";
    @Container static final PostgreSQLContainer<?> postgres = create();
    @Container static final GenericContainer<?> redis = new GenericContainer<>("redis:7.2.5-alpine3.20")
            .withExposedPorts(6379);
    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
        registry.add("spring.data.redis.password", () -> "");
    }
    @Autowired ProductService service;
    @Autowired ProductRepository repository;
    @Autowired ProductIngestionReconciliationJob reconciliation;
    @Autowired ProductAiIngestionMetrics metrics;
    @Autowired JdbcTemplate jdbc;
    @Autowired Clock clock;
    @Autowired MeterRegistry registry;
    @Autowired @Qualifier("ingestionExecutor") ThreadPoolTaskExecutor executor;
    @MockBean AiServiceClient client;
    private UUID sellerId;

    @BeforeEach void setUp() {
        sellerId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO sellers(id,name,email,password,plan,whatsapp_status,created_at,updated_at)
                VALUES (?,'Synthetic reconciliation merchant',?,'hash','FREE','READY',now(),now())
                """, sellerId, "reconciliation-" + sellerId + "@example.test");
        healthyAi();
    }
    @AfterEach void cleanUp() {
        quiescent();
        jdbc.update("DELETE FROM products WHERE seller_id=?", sellerId);
        jdbc.update("DELETE FROM sellers WHERE id=?", sellerId);
    }

    @Test
    void csvOutagePersistsFiveProductsAndRecoversAllWithoutAnotherImport() {
        doThrow(new ResourceAccessException("private synthetic transport diagnostic"))
                .when(client).ingestProductBatch(any());
        String csv = "name,description,price,category,stock\n";
        for (int index = 0; index < 5; index++) csv += "Outage fixture " + index + ",Description,10,Maison,2\n";
        var result = service.bulkImportProducts(sellerId, new MockMultipartFile("file", "products.csv", "text/csv",
                csv.getBytes(StandardCharsets.UTF_8)));
        assertThat(result.importedCount()).isEqualTo(5);
        await().atMost(10, SECONDS).until(() -> count("products", "ai_ingestion_status='FAILED'") == 5);
        quiescent();
        assertThat(count("products", "true")).isEqualTo(5);
        assertThat(count("product_import_receipts", "true")).isEqualTo(1);
        ageAll(Duration.ofMinutes(3));
        reconciliation.reconcile();
        verify(client, never()).ingestProduct(any()); // service-wide outage never fans out into five retries
        assertThat(count("products", "ai_ingestion_attempts=2")).isEqualTo(5);
        metrics.refreshIndexCounts();
        assertThat(gauge("product.ai.ingestion.indexed")).isZero();
        assertThat(gauge("product.ai.ingestion.missing")).isEqualTo(5);
        assertThat(gauge("product.ai.catalog.indexing.degraded")).isEqualTo(1);
        healthyAi();
        ageAll(Duration.ofMinutes(3));
        reconciliation.reconcile();
        assertThat(count("products", "ai_ingestion_status='SUCCESS'")).isEqualTo(5);
        assertThat(count("product_embeddings", "true")).isEqualTo(5);
        assertThat(count("product_import_receipts", "true")).isEqualTo(1);
        assertThat(recoverable()).isEmpty();
        metrics.refreshIndexCounts();
        assertThat(gauge("product.ai.ingestion.indexed")).isEqualTo(5);
        assertThat(gauge("product.ai.ingestion.missing")).isZero();
        assertThat(gauge("product.ai.catalog.indexing.degraded")).isZero();
    }

    @Test
    void cappedFailuresRetryHourlyAndRecentCappedFailuresWait() {
        Product old = product("Old capped fixture");
        Product recent = product("Recent capped fixture");
        old.setAiIngestionStatus(Product.AiIngestionStatus.FAILED);
        old.setAiIngestionAttempts(12);
        old.setAiIngestionUpdatedAt(clock.instant().minus(Duration.ofHours(2)));
        recent.setAiIngestionStatus(Product.AiIngestionStatus.FAILED);
        recent.setAiIngestionAttempts(12);
        recent.setAiIngestionUpdatedAt(clock.instant().minus(Duration.ofMinutes(30)));
        repository.saveAllAndFlush(List.of(old, recent));
        assertThat(recoverable()).extracting(Product::getId).containsExactly(old.getId());
        reconciliation.reconcile();
        assertThat(repository.findById(old.getId()).orElseThrow().getAiIngestionStatus()).isEqualTo(Product.AiIngestionStatus.SUCCESS);
        assertThat(repository.findById(old.getId()).orElseThrow().getAiIngestionAttempts()).isEqualTo(13);
        assertThat(repository.findById(recent.getId()).orElseThrow().getAiIngestionAttempts()).isEqualTo(12);
        assertThat(count("product_embeddings", "true")).isEqualTo(1);
        assertThat(recoverable()).isEmpty();
    }

    @Test
    void successWithDeletedEmbeddingIsDegradedAndAutomaticallyRepaired() throws Exception {
        Product product = repository.saveAndFlush(product("Previously indexed fixture"));
        commitEmbedding(ProductAiIngestionPayload.request(ProductCreatedEvent.fromEntity(product)));
        product.setAiIngestionStatus(Product.AiIngestionStatus.SUCCESS);
        product.setAiIngestionUpdatedAt(clock.instant().minus(Duration.ofMinutes(3)));
        repository.saveAndFlush(product);
        jdbc.update("DELETE FROM product_embeddings WHERE product_id=?", product.getId());
        metrics.refreshIndexCounts();
        assertThat(gauge("product.ai.ingestion.pending")).isZero();
        assertThat(gauge("product.ai.ingestion.failed.products")).isZero();
        assertThat(gauge("product.ai.ingestion.indexed")).isZero();
        assertThat(gauge("product.ai.catalog.indexing.degraded")).isEqualTo(1);
        assertThat(recoverable()).extracting(Product::getId).containsExactly(product.getId());
        reconciliation.reconcile();
        assertThat(count("product_embeddings", "true")).isEqualTo(1);
        assertThat(recoverable()).isEmpty();
        metrics.refreshIndexCounts();
        assertThat(gauge("product.ai.ingestion.indexed")).isEqualTo(1);
        assertThat(gauge("product.ai.catalog.indexing.degraded")).isZero();
    }

    @Test
    void mismatchedTenantHashAndModelCannotCountAsCurrentIndexCoverage() throws Exception {
        Product product = repository.saveAndFlush(product("  Produit عربي\t"));
        product.setDescription("\nDescription\r");
        product.setCategory("\tMaison  ");
        product.setAiIngestionStatus(Product.AiIngestionStatus.SUCCESS);
        product.setAiIngestionUpdatedAt(clock.instant().minus(Duration.ofMinutes(3)));
        repository.saveAndFlush(product);
        commitEmbedding(ProductAiIngestionPayload.request(ProductCreatedEvent.fromEntity(product)));
        assertThat(recoverable()).isEmpty(); // SQL hash and Java E5 passage agree for Unicode and trim
        jdbc.update("UPDATE product_embeddings SET model_version='obsolete-fixture-model' WHERE product_id=?", product.getId());
        assertThat(recoverable()).extracting(Product::getId).containsExactly(product.getId());
        metrics.refreshIndexCounts();
        assertThat(gauge("product.ai.ingestion.indexed")).isZero();
        reconciliation.reconcile();
        ageAll(Duration.ofMinutes(3));
        jdbc.update("UPDATE product_embeddings SET content_hash=repeat('f',64) WHERE product_id=?", product.getId());
        assertThat(recoverable()).extracting(Product::getId).containsExactly(product.getId());
        reconciliation.reconcile();
        ageAll(Duration.ofMinutes(3));
        // V20's composite FK prevents an embedding from being reassigned to another seller.
        assertThatThrownBy(() -> jdbc.update("UPDATE product_embeddings SET seller_id=? WHERE product_id=?",
                UUID.randomUUID(), product.getId())).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(recoverable()).isEmpty();
        metrics.refreshIndexCounts();
        assertThat(gauge("product.ai.ingestion.indexed")).isEqualTo(1);
    }

    @Test
    void uuidUpdateDuringOutageReplacesOldSearchRepresentationAfterRecovery() {
        var created = service.createProduct(sellerId, new ProductDTOs.CreateProductRequest(
                "Old fixture name", "Old fixture description", new BigDecimal("850"), "Informatique", 18), null);
        await().atMost(10, SECONDS).until(() -> count("products", "ai_ingestion_status='SUCCESS'") == 1);
        quiescent();
        doThrow(new ResourceAccessException("synthetic AI outage")).when(client).ingestProduct(any());
        var updated = service.updateProduct(sellerId, created.id(), new ProductDTOs.UpdateProductRequest(
                "New fixture name", "New fixture description", new BigDecimal("900"), "Informatique actuelle", 3), null);
        assertThat(updated.id()).isEqualTo(created.id());
        await().atMost(10, SECONDS).until(() -> count("products", "ai_ingestion_status='FAILED'") == 1);
        quiescent();
        assertThat(jdbc.queryForObject("SELECT content FROM product_embeddings WHERE product_id=?", String.class, created.id()))
                .contains("Old fixture name");
        ageAll(Duration.ofMinutes(3));
        reconciliation.reconcile();
        Product current = repository.findById(created.id()).orElseThrow();
        assertThat(current.getPrice()).isEqualByComparingTo("900");
        assertThat(current.getStockQuantity()).isEqualTo(3);
        assertThat(current.getAiIngestionStatus()).isEqualTo(Product.AiIngestionStatus.SUCCESS);
        assertThat(jdbc.queryForObject("SELECT content FROM product_embeddings WHERE product_id=?", String.class, created.id()))
                .isEqualTo("New fixture name | Informatique actuelle | New fixture description");
        assertThat(count("products", "true")).isEqualTo(1);
        assertThat(count("product_embeddings", "true")).isEqualTo(1);
    }

    private void healthyAi() {
        doAnswer(invocation -> {
            AiModels.BatchIngestRequest request = invocation.getArgument(0);
            for (AiModels.IngestRequest item : request.items()) commitEmbedding(item);
            return new AiModels.BatchIngestResponse(request.items().size(), 0, List.of());
        }).when(client).ingestProductBatch(any());
        doAnswer(invocation -> {
            AiModels.IngestRequest request = invocation.getArgument(0);
            commitEmbedding(request);
            return new AiModels.IngestResponse("success", "Synthetic index committed", request.productId());
        }).when(client).ingestProduct(any());
    }
    private void commitEmbedding(AiModels.IngestRequest request) throws Exception {
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(("passage: " + request.content()).getBytes(StandardCharsets.UTF_8)));
        jdbc.update("""
                INSERT INTO product_embeddings(product_id,seller_id,embedding,content_hash,content,model_version)
                VALUES (?,?,?::vector,?,?,?) ON CONFLICT (product_id) DO UPDATE SET
                  seller_id=EXCLUDED.seller_id, embedding=EXCLUDED.embedding, content_hash=EXCLUDED.content_hash,
                  content=EXCLUDED.content, model_version=EXCLUDED.model_version
                """, UUID.fromString(request.productId()), request.sellerId(), VECTOR, hash, request.content(), MODEL);
    }
    private Product product(String name) {
        Product product = new Product();
        product.setSellerId(sellerId);
        product.setName(name);
        product.setDescription("Synthetic description");
        product.setCategory("Maison");
        product.setPrice(new BigDecimal("10"));
        product.setStockQuantity(2);
        return product;
    }
    private List<Product> recoverable() {
        Instant now = clock.instant();
        return repository.findRecoverableIngestions(now.minus(Duration.ofMinutes(2)), now.minus(Duration.ofHours(1)),
                10, MODEL, PageRequest.of(0, 50));
    }
    private void ageAll(Duration duration) {
        jdbc.update("UPDATE products SET ai_ingestion_updated_at=? WHERE seller_id=?",
                java.sql.Timestamp.from(clock.instant().minus(duration)), sellerId);
    }
    private int count(String table, String condition) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE seller_id=? AND " + condition,
                Integer.class, sellerId);
    }
    private double gauge(String name) { return registry.get(name).gauge().value(); }
    private void quiescent() {
        await().atMost(10, SECONDS).until(() -> executor.getActiveCount() == 0 && executor.getThreadPoolExecutor().getQueue().isEmpty());
    }
}
