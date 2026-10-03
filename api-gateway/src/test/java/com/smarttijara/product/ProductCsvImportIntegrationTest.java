package com.smarttijara.product;

import static com.smarttijara.testsupport.CsrfTestSupport.givenWithCsrf;
import static com.smarttijara.testsupport.PgVectorPostgresContainer.create;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.ai.AiModels;
import com.smarttijara.ai.AiServiceClient;
import com.smarttijara.security.JwtUtils;
import io.restassured.RestAssured;
import io.restassured.builder.MultiPartSpecBuilder;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Real HTTP, PostgreSQL commit/rollback, seller ownership and asynchronous ingestion. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
@ActiveProfiles("test")
@Import(ProductCsvImportIntegrationTest.FailureConfiguration.class)
class ProductCsvImportIntegrationTest {

    @Container static final PostgreSQLContainer<?> postgres = create();
    @Container static final GenericContainer<?> redis = new GenericContainer<>("redis:7.2.5-alpine3.20")
            .withExposedPorts(6379);

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
        registry.add("spring.data.redis.password", () -> "");
    }

    @LocalServerPort int port;
    @Autowired ProductService productService;
    @Autowired ProductRepository productRepository;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired JwtUtils jwtUtils;
    @Autowired ObjectMapper objectMapper;
    @Autowired ReceiptFailureAspect receiptFailureAspect;
    @MockBean AiServiceClient aiServiceClient;
    @Autowired @Qualifier("ingestionExecutor") ThreadPoolTaskExecutor ingestionExecutor;

    private UUID sellerId;
    private UUID otherSellerId;
    private String token;

    @BeforeEach
    void setUp() {
        sellerId = insertSeller();
        otherSellerId = insertSeller();
        token = jwtUtils.generateToken(sellerId, "CSV synthetic merchant", Set.of("SELLER"));
        receiptFailureAspect.failNext.set(false);
        receiptFailureAspect.failSaveNext.set(false);
        when(aiServiceClient.ingestProductBatch(any())).thenAnswer(invocation -> {
            AiModels.BatchIngestRequest request = invocation.getArgument(0);
            return new AiModels.BatchIngestResponse(request.items().size(), 0, List.of());
        });
    }

    @AfterEach
    void cleanUp() {
        // A late successful older snapshot legitimately leaves the current product PENDING
        // for reconciliation. Wait for actual listener quiescence rather than a terminal status.
        await().atMost(10, SECONDS).until(() -> ingestionExecutor.getActiveCount() == 0
                && ingestionExecutor.getThreadPoolExecutor().getQueue().isEmpty());
        jdbcTemplate.update("DELETE FROM products WHERE seller_id IN (?, ?)", sellerId, otherSellerId);
        jdbcTemplate.update("DELETE FROM sellers WHERE id IN (?, ?)", sellerId, otherSellerId);
    }

    @Test
    void downloadedOfficialTemplateRoundTripsThroughRealApiAndProductListing() {
        Response template = RestAssured.given().port(port).header("Authorization", "Bearer " + token)
                .get("/api/products/import/template");
        assertThat(template.statusCode()).isEqualTo(200);
        assertThat(template.contentType()).contains("text/csv").containsIgnoringCase("UTF-8");
        assertThat(template.header("Content-Disposition")).contains("smarttijara-produits.csv");
        String headers = template.asString().stripTrailing();
        // Populate by the template's actual columns, so a template/parser drift fails this test.
        Map<String, String> values = Map.of("name", "Template round trip", "description", "Description",
                "price", "129.50", "stock", "0", "category", "Maison");
        String row = java.util.Arrays.stream(headers.split(","))
                .map(column -> values.getOrDefault(column.trim().toLowerCase(java.util.Locale.ROOT), ""))
                .collect(java.util.stream.Collectors.joining(","));
        byte[] csv = (headers + "\n" + row + "\n").getBytes(StandardCharsets.UTF_8);

        Response analysis = request(csv, null).post("/api/products/import/analyze");
        assertThat(analysis.statusCode()).isEqualTo(200);
        assertThat(analysis.jsonPath().getBoolean("officialTemplate")).isTrue();
        assertThat(analysis.jsonPath().getInt("validRows")).isEqualTo(1);
        assertThat(productCount(sellerId)).isZero();
        Response imported = request(csv, null).post("/api/products/bulk-import");
        assertThat(imported.statusCode()).isEqualTo(200);
        assertThat(imported.jsonPath().getInt("importedCount")).isEqualTo(1);
        Response list = RestAssured.given().port(port).header("Authorization", "Bearer " + token)
                .get("/api/products");
        assertThat(list.statusCode()).isEqualTo(200);
        assertThat(list.jsonPath().getList("content.name", String.class)).containsExactly("Template round trip");
        assertThat(list.jsonPath().getInt("content[0].stockQuantity")).isZero();
    }

    @Test
    void foreignColumnsAreAnalyzedAndConfirmedWithoutTrustingClientRows() throws Exception {
        byte[] csv = bytes("product_name;prix;quantite;categorie\nProduit français;120.25;3;Maison\n");
        Response analysis = request(csv, null).post("/api/products/import/analyze");
        assertThat(analysis.statusCode()).isEqualTo(200);
        assertThat(analysis.jsonPath().getBoolean("canImport")).isTrue();
        assertThat(analysis.jsonPath().getString("delimiter")).isEqualTo(";");
        Map<String, Integer> mappings = analysis.jsonPath().getMap("mappings", String.class, Integer.class);
        Response imported = request(csv, new ProductCsvImportDTOs.ImportOptions(mappings))
                .post("/api/products/bulk-import");
        assertThat(imported.statusCode()).isEqualTo(200);
        assertThat(imported.jsonPath().getInt("importedCount")).isEqualTo(1);
        assertThat(productService.getProducts(sellerId, PageRequest.of(0, 20)).getContent())
                .extracting(ProductDTOs.ProductResponse::name).containsExactly("Produit français");
    }

    @Test
    void ambiguousSaleAndPurchasePricesRequireExplicitMappingBeforeAnyPersistence() throws Exception {
        byte[] csv = bytes("nom,prix_achat,prix_vente,stock\nArticle,400,650,2\n");
        Response analysis = request(csv, null).post("/api/products/import/analyze");
        assertThat(analysis.jsonPath().getBoolean("requiresConfirmation")).isTrue();
        assertThat(analysis.jsonPath().getBoolean("canImport")).isFalse();
        Response refused = request(csv, null).post("/api/products/bulk-import");
        assertThat(refused.statusCode()).isEqualTo(400);
        assertThat(refused.jsonPath().getString("code")).isEqualTo("CSV_MAPPING_REQUIRED");
        assertThat(productCount(sellerId)).isZero();
        Response selected = request(csv, options("name", 0, "price", 2, "stock", 3))
                .post("/api/products/bulk-import");
        assertThat(selected.statusCode()).isEqualTo(200);
        assertThat(productRepository.findBySellerId(sellerId, PageRequest.of(0, 20)).getContent().get(0).getPrice())
                .isEqualByComparingTo("650");
    }

    @Test
    void maliciousMappingToNonNumericDescriptionFailsWithoutAReceiptOrProducts() throws Exception {
        byte[] csv = bytes("name,price,stock,description\nArticle,100,2,not a price\n");
        Response response = request(csv, options("name", 0, "price", 3, "stock", 2))
                .post("/api/products/bulk-import");
        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.jsonPath().getString("code")).isEqualTo("CSV_NO_VALID_ROWS");
        assertThat(response.jsonPath().getList("rowErrors")).isNotEmpty();
        assertThat(productCount(sellerId)).isZero();
        assertThat(receiptCount(sellerId)).isZero();
    }

    @Test
    void partialImportCommitsOnlyValidRowsAndReportsInvalidLine() {
        Response response = request(bytes("name,price,stock\nGood,10,0\nBad,-1,5\n"), null)
                .post("/api/products/bulk-import");
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.jsonPath().getString("status")).isEqualTo("PARTIAL_SUCCESS");
        assertThat(response.jsonPath().getInt("importedCount")).isEqualTo(1);
        assertThat(response.jsonPath().getInt("invalidRows")).isEqualTo(1);
        assertThat(response.jsonPath().getList("rowErrors.rowNumber", Integer.class)).contains(3);
        assertThat(productCount(sellerId)).isEqualTo(1);
    }

    @Test
    void allInvalidRowsNeverReturnZeroProductSuccess() {
        Response response = request(bytes("name,price,stock\nBad,-5,-2\n"), null)
                .post("/api/products/bulk-import");
        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.jsonPath().getString("status")).isEqualTo("ERROR");
        assertThat(response.jsonPath().getString("code")).isEqualTo("CSV_NO_VALID_ROWS");
        assertThat(productCount(sellerId)).isZero();
        assertThat(receiptCount(sellerId)).isZero();
        verify(aiServiceClient, never()).ingestProductBatch(any());
    }

    @Test
    void malformedMappingJsonReturnsStructuredMerchantError() {
        Response response = givenWithCsrf(port).header("Authorization", "Bearer " + token)
                .multiPart("file", "products.csv", bytes("name,price,stock\nSafe,10,1\n"), "text/csv")
                .multiPart(new MultiPartSpecBuilder(bytes("{\"mappings\": {\"price\": \"invalid\"}}"))
                        .controlName("options").mimeType("application/json").build())
                .post("/api/products/bulk-import");
        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.jsonPath().getString("code")).isEqualTo("CSV_INVALID_MAPPING");
        assertThat(response.asString()).doesNotContain("JsonParseException", "NumberFormatException", "stackTrace");
        assertThat(productCount(sellerId)).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"1.9", "\"1\""})
    void mappingIndicesAreStrictJsonIntegersAtTheHttpBoundary(String priceIndexJson) {
        String options = "{\"mappings\": {\"name\": 0, \"price\": " + priceIndexJson + ", \"stock\": 2}}";
        Response response = givenWithCsrf(port).header("Authorization", "Bearer " + token)
                .multiPart("file", "products.csv", bytes("name,price,stock\nSafe,10,1\n"), "text/csv")
                .multiPart(new MultiPartSpecBuilder(bytes(options))
                        .controlName("options").mimeType("application/json").build())
                .post("/api/products/bulk-import");
        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.jsonPath().getString("code")).isEqualTo("CSV_INVALID_MAPPING");
        assertThat(productCount(sellerId)).isZero();
        assertThat(receiptCount(sellerId)).isZero();
    }

    @Test
    void frameworkFileLimitReturnsStructured413RatherThanServerError() {
        byte[] oversized = new byte[ProductCsvImportAnalyzer.MAX_FILE_SIZE_BYTES + 1];
        java.util.Arrays.fill(oversized, (byte) 'x');
        Response response = request(oversized, null).post("/api/products/import/analyze");
        assertThat(response.statusCode()).isEqualTo(413);
        assertThat(response.jsonPath().getString("code")).isEqualTo("CSV_FILE_TOO_LARGE");
        assertThat(response.jsonPath().getString("status")).isEqualTo("ERROR");
        assertThat(productCount(sellerId)).isZero();
    }

    @Test
    void repeatedFileWithSameEffectiveMappingReturnsConflictAndCreatesNoExtraProducts() throws Exception {
        byte[] csv = bytes("name,price,stock\nReplay,99.99,3\n");
        assertThat(request(csv, null).post("/api/products/bulk-import").statusCode()).isEqualTo(200);
        // Explicit and automatic selections describe the same import and share its receipt.
        Response duplicate = request(csv, options("stock", 2, "price", 1, "name", 0))
                .post("/api/products/bulk-import");
        assertThat(duplicate.statusCode()).isEqualTo(409);
        assertThat(duplicate.jsonPath().getString("code")).isEqualTo("CSV_ALREADY_IMPORTED");
        assertThat(duplicate.jsonPath().getString("status")).isEqualTo("ERROR");
        assertThat(productCount(sellerId)).isEqualTo(1);
        assertThat(receiptCount(sellerId)).isEqualTo(1);
    }

    @Test
    void concurrentIdenticalImportsHaveOneCommittedWinner() throws Exception {
        int requests = 5;
        ExecutorService executor = Executors.newFixedThreadPool(requests);
        CountDownLatch ready = new CountDownLatch(requests);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<String>> futures = new ArrayList<>();
        try {
            for (int index = 0; index < requests; index++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    assertThat(start.await(10, SECONDS)).isTrue();
                    try {
                        productService.bulkImportProducts(sellerId, file("name,price,stock\nConcurrent,9.99,1\n"));
                        return "IMPORTED";
                    } catch (ProductCsvImportException exception) {
                        return exception.response().code();
                    }
                }));
            }
            assertThat(ready.await(10, SECONDS)).isTrue();
            start.countDown();
            List<String> results = new ArrayList<>();
            for (Future<String> future : futures) results.add(future.get(30, SECONDS));
            assertThat(results).filteredOn("IMPORTED"::equals).hasSize(1);
            assertThat(results).filteredOn("CSV_ALREADY_IMPORTED"::equals).hasSize(4);
            assertThat(productCount(sellerId)).isEqualTo(1);
            assertThat(receiptCount(sellerId)).isEqualTo(1);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void receiptsAndProductsAreIsolatedBySellerAndCsvIdentityIsNeverAnEntityId() {
        UUID hostileProductId = UUID.randomUUID();
        String csv = "id,name,price,stock,sellerId\n" + hostileProductId + ",Shared,12,1," + otherSellerId + "\n";
        productService.bulkImportProducts(sellerId, file(csv));
        productService.bulkImportProducts(otherSellerId, file(csv));
        assertThat(productCount(sellerId)).isEqualTo(1);
        assertThat(productCount(otherSellerId)).isEqualTo(1);
        assertThat(receiptCount(sellerId)).isEqualTo(1);
        assertThat(receiptCount(otherSellerId)).isEqualTo(1);
        assertThat(productRepository.findById(hostileProductId)).isEmpty();
        assertThat(productRepository.findBySellerId(sellerId, PageRequest.of(0, 20)).getContent())
                .allMatch(product -> product.getSellerId().equals(sellerId));
    }

    @Test
    void failureAfterReceiptClaimRollsBackReceiptAndAllowsAnExplicitRetry() {
        receiptFailureAspect.failNext.set(true);
        String csv = "name,price,stock\nRetry after rollback,25,4\n";
        assertThatThrownBy(() -> productService.bulkImportProducts(sellerId, file(csv)))
                .isInstanceOf(IllegalStateException.class).hasMessage("Synthetic failure after receipt claim");
        assertThat(productCount(sellerId)).isZero();
        assertThat(receiptCount(sellerId)).isZero();
        verify(aiServiceClient, never()).ingestProductBatch(any());
        assertThat(productService.bulkImportProducts(sellerId, file(csv)).importedCount()).isEqualTo(1);
        assertThat(receiptCount(sellerId)).isEqualTo(1);
    }

    @Test
    void asynchronousAiFailureDoesNotUndoSuccessfulImportOrItsReceipt() {
        doThrow(new ResourceAccessException("Synthetic AI temporarily unavailable"))
                .when(aiServiceClient).ingestProductBatch(any());
        Response imported = request(bytes("name,price,stock\nAI unavailable,59,2\n"), null)
                .post("/api/products/bulk-import");
        assertThat(imported.statusCode()).isEqualTo(200);
        assertThat(imported.jsonPath().getInt("importedCount")).isEqualTo(1);
        await().atMost(10, SECONDS).untilAsserted(() -> assertThat(jdbcTemplate.queryForObject("""
                SELECT ai_ingestion_status FROM products WHERE seller_id = ?
                """, String.class, sellerId)).isEqualTo("FAILED"));
        assertThat(productCount(sellerId)).isEqualTo(1);
        assertThat(receiptCount(sellerId)).isEqualTo(1);
    }

    @Test
    void importEndpointsRequireAuthenticationAndReceiptsCascadeOnSellerDeletion() {
        assertThat(RestAssured.given().port(port).get("/api/products/import/template").statusCode()).isEqualTo(401);
        Response unauthenticated = givenWithCsrf(port).multiPart("file", "products.csv",
                bytes("name,price,stock\nUnauthenticated,10,1\n"), "text/csv")
                .post("/api/products/import/analyze");
        assertThat(unauthenticated.statusCode()).isEqualTo(401);
        assertThat(productCount(sellerId)).isZero();
        productService.bulkImportProducts(sellerId, file("name,price,stock\nCascade receipt,10,1\n"));
        await().atMost(10, SECONDS).until(() -> jdbcTemplate.queryForObject("""
                SELECT count(*) FROM products WHERE seller_id = ? AND ai_ingestion_status = 'PENDING'
                """, Integer.class, sellerId) == 0);
        jdbcTemplate.update("DELETE FROM products WHERE seller_id = ?", sellerId);
        jdbcTemplate.update("DELETE FROM sellers WHERE id = ?", sellerId);
        assertThat(receiptCount(sellerId)).isZero();
    }

    @Test
    void changedCsvCreatesNewUuidsInsteadOfMatchingProductNamesOrExternalIdentifiers() {
        String first = "name,price,stock,sku,reference\nSame product name,10,1,SOURCE-001,SOURCE-REF\n";
        String changed = "name,price,stock,sku,reference\nSame product name,20,2,SOURCE-001,SOURCE-REF\n";
        assertThat(productService.bulkImportProducts(sellerId, file(first)).importedCount()).isEqualTo(1);
        assertThat(productService.bulkImportProducts(sellerId, file(changed)).importedCount()).isEqualTo(1);
        List<Product> products = productRepository.findBySellerId(sellerId, PageRequest.of(0, 20)).getContent();
        assertThat(products).hasSize(2);
        assertThat(products).extracting(Product::getId).doesNotHaveDuplicates();
        assertThat(products).extracting(Product::getName).containsOnly("Same product name");
        assertThat(products.stream().map(product -> product.getPrice().stripTrailingZeros().toPlainString()).toList())
                .containsExactlyInAnyOrder("10", "20");
        assertThatThrownBy(() -> productService.bulkImportProducts(sellerId, file(changed)))
                .isInstanceOfSatisfying(ProductCsvImportException.class,
                        exception -> assertThat(exception.response().code()).isEqualTo("CSV_ALREADY_IMPORTED"));
        assertThat(productCount(sellerId)).isEqualTo(2);
    }

    @Test
    void productAndImportApiExposeNoRetiredReferenceOrUpsertFields() throws Exception {
        Map<String, Object> body = Map.of("name", "Manual UUID product", "description", "Description",
                "price", 20, "stockQuantity", 2, "category", "General");
        Response created = givenWithCsrf(port).header("Authorization", "Bearer " + token)
                .multiPart(new MultiPartSpecBuilder(objectMapper.writeValueAsBytes(body))
                        .controlName("product").mimeType("application/json").charset(StandardCharsets.UTF_8).build())
                .post("/api/products");
        assertThat(created.statusCode()).isEqualTo(201);
        assertThat(created.jsonPath().getMap("$")).doesNotContainKeys("sku", "reference");
        byte[] csv = bytes("name,price,stock\nImported UUID product,30,3\n");
        Response analysis = request(csv, null).post("/api/products/import/analyze");
        assertThat(analysis.jsonPath().getMap("$")).doesNotContainKeys("createdCount", "updatedCount", "rowsWithoutSku");
        assertThat(analysis.jsonPath().getMap("preview[0]")).doesNotContainKeys("sku", "action");
        Response imported = request(csv, null).post("/api/products/bulk-import");
        assertThat(imported.statusCode()).isEqualTo(200);
        assertThat(imported.jsonPath().getMap("$")).doesNotContainKeys("createdCount", "updatedCount", "rejectedCount");
    }

    @Test
    void failedProductFlushRollsBackCreatedProductsAndReceiptTogether() {
        receiptFailureAspect.failSaveNext.set(true);
        String csv = "name,price,stock\nRollback product,15,2\n";
        assertThatThrownBy(() -> productService.bulkImportProducts(sellerId, file(csv)))
                .isInstanceOf(IllegalStateException.class).hasMessage("Synthetic failure after product flush");
        assertThat(productCount(sellerId)).isZero();
        assertThat(receiptCount(sellerId)).isZero();
        assertThat(productService.bulkImportProducts(sellerId, file(csv)).importedCount()).isEqualTo(1);
    }

    private RequestSpecification request(byte[] csv, ProductCsvImportDTOs.ImportOptions options) {
        RequestSpecification request = givenWithCsrf(port).header("Authorization", "Bearer " + token)
                .contentType(ContentType.MULTIPART).multiPart("file", "products.csv", csv, "text/csv");
        if (options != null) {
            try {
                request.multiPart(new MultiPartSpecBuilder(objectMapper.writeValueAsBytes(options))
                        .controlName("options").mimeType("application/json").charset(StandardCharsets.UTF_8).build());
            } catch (Exception exception) {
                throw new IllegalStateException(exception);
            }
        }
        return request;
    }

    private static ProductCsvImportDTOs.ImportOptions options(Object... pairs) {
        Map<String, Integer> mappings = new java.util.LinkedHashMap<>();
        for (int index = 0; index < pairs.length; index += 2) {
            mappings.put((String) pairs[index], (Integer) pairs[index + 1]);
        }
        return new ProductCsvImportDTOs.ImportOptions(mappings);
    }

    private UUID insertSeller() {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO sellers(id,name,email,password,plan,whatsapp_status,created_at,updated_at)
                VALUES (?, 'Synthetic CSV merchant', ?, 'hashed-fixture', 'FREE', 'READY', now(), now())
                """, id, "csv-" + id + "@example.test");
        return id;
    }

    private int productCount(UUID id) {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM products WHERE seller_id = ?", Integer.class, id);
    }

    private int receiptCount(UUID id) {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM product_import_receipts WHERE seller_id = ?", Integer.class, id);
    }

    private static byte[] bytes(String csv) { return csv.getBytes(StandardCharsets.UTF_8); }
    private static MockMultipartFile file(String csv) {
        return new MockMultipartFile("file", "products.csv", "text/csv", bytes(csv));
    }

    @TestConfiguration
    static class FailureConfiguration {
        @Bean ReceiptFailureAspect receiptFailureAspect() { return new ReceiptFailureAspect(); }
    }

    @Aspect
    static class ReceiptFailureAspect {
        final AtomicBoolean failNext = new AtomicBoolean();
        final AtomicBoolean failSaveNext = new AtomicBoolean();

        @Around("execution(* com.smarttijara.product.ProductImportReceiptRepository.claim(..))")
        Object failAfterClaim(ProceedingJoinPoint point) throws Throwable {
            Object result = point.proceed();
            if (failNext.getAndSet(false)) throw new IllegalStateException("Synthetic failure after receipt claim");
            return result;
        }

        @Around("bean(productRepository) && execution(* saveAllAndFlush(..))")
        Object failAfterProductFlush(ProceedingJoinPoint point) throws Throwable {
            Object result = point.proceed();
            if (failSaveNext.getAndSet(false)) throw new IllegalStateException("Synthetic failure after product flush");
            return result;
        }
    }
}
