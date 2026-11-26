package com.smarttijara.migration;

import static com.smarttijara.testsupport.PgVectorPostgresContainer.create;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Real upgrade from an applied V33, plus the complete migration chain on a fresh database. */
@Testcontainers
class FlywayV34RemoveProductSkuMigrationTest {
    @Container static final PostgreSQLContainer<?> upgraded = create();
    @Container static final PostgreSQLContainer<?> fresh = create();
    private static JdbcTemplate jdbc;
    private static JdbcTemplate freshJdbc;
    private static DriverManagerDataSource upgradedDataSource;
    private static final UUID sellerId = UUID.randomUUID();
    private static final UUID productId = UUID.randomUUID();
    private static Map<String, Object> productBefore;
    private static Map<String, Object> embeddingBefore;
    private static Map<String, Object> receiptBefore;

    @BeforeAll
    static void migrate() {
        configuration(upgraded).target("33").load().migrate();
        upgradedDataSource = new DriverManagerDataSource(upgraded.getJdbcUrl(), upgraded.getUsername(), upgraded.getPassword());
        jdbc = new JdbcTemplate(upgradedDataSource);
        jdbc.update("""
                INSERT INTO sellers(id,name,email,password,created_at,updated_at)
                VALUES (?,'Existing migration merchant',?,'hash',now(),now())
                """, sellerId, sellerId + "@example.test");
        jdbc.update("""
                INSERT INTO products(id,seller_id,sku,name,description,price,category,stock_quantity,cover_image_url,created_at,updated_at)
                VALUES (?,?,'RETIRED-REFERENCE','Existing product','Description preserved',49.90,'Maison',4,'https://example.test/image',now(),now())
                """, productId, sellerId);
        String vector = "[" + String.join(",", java.util.Collections.nCopies(768, "0.01")) + "]";
        jdbc.update("""
                INSERT INTO product_embeddings(product_id,seller_id,embedding,content_hash,content,model_version)
                VALUES (?,?,?::vector,repeat('b',64),'Existing product embedding','multilingual-e5-base-v1')
                """, productId, sellerId, vector);
        jdbc.update("""
                INSERT INTO product_import_receipts(seller_id,fingerprint,imported_count)
                VALUES (?,repeat('a',64),1)
                """, sellerId);
        productBefore = productRow();
        embeddingBefore = embeddingRow();
        receiptBefore = receiptRow();
        configuration(upgraded).load().migrate();
        configuration(fresh).load().migrate();
        freshJdbc = new JdbcTemplate(new DriverManagerDataSource(fresh.getJdbcUrl(), fresh.getUsername(), fresh.getPassword()));
    }

    @Test
    void migrationRemovesRetiredColumnAndItsIndexFromAppliedV33() {
        assertRetiredSchemaAbsent(jdbc);
        assertThat(jdbc.queryForObject("SELECT success FROM flyway_schema_history WHERE version='33'", Boolean.class)).isTrue();
        assertThat(jdbc.queryForObject("SELECT success FROM flyway_schema_history WHERE version='34'", Boolean.class)).isTrue();
        configuration(upgraded).load().validate();
    }

    @Test
    void existingProductUuidSellerFieldsAndImageRemainUnchanged() {
        assertThat(productRow()).isEqualTo(productBefore);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM products WHERE id=? AND seller_id=?", Integer.class,
                productId, sellerId)).isEqualTo(1);
    }

    @Test
    void existingEmbeddingAndItsProductIdentityRemainUnchanged() {
        assertThat(embeddingRow()).isEqualTo(embeddingBefore);
    }

    @Test
    void importReceiptAndSellerRemainUnchanged() {
        assertThat(receiptRow()).isEqualTo(receiptBefore);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM sellers WHERE id=?", Integer.class, sellerId)).isEqualTo(1);
    }

    @Test
    void freshDatabaseMigratesThroughV33AndV34WithoutAnActiveReferenceColumn() {
        assertRetiredSchemaAbsent(freshJdbc);
        assertThat(freshJdbc.queryForObject("SELECT count(*) FROM flyway_schema_history WHERE success AND version IN ('32','33','34')",
                Integer.class)).isEqualTo(3);
        assertThat(freshJdbc.queryForObject("SELECT to_regclass('product_import_receipts')::text", String.class)).isEqualTo("product_import_receipts");
        configuration(fresh).load().validate();
    }

    @Test
    void removalScriptIsSafeWhenRetiredObjectsAreAlreadyAbsent() {
        ResourceDatabasePopulator script = new ResourceDatabasePopulator(
                new ClassPathResource("db/migration/V34__remove_product_sku.sql"));
        script.execute(upgradedDataSource);
        assertRetiredSchemaAbsent(jdbc);
        assertThat(productRow()).isEqualTo(productBefore);
        assertThat(embeddingRow()).isEqualTo(embeddingBefore);
        assertThat(receiptRow()).isEqualTo(receiptBefore);
    }

    private static void assertRetiredSchemaAbsent(JdbcTemplate database) {
        assertThat(database.queryForObject("""
                SELECT count(*) FROM information_schema.columns
                WHERE table_schema='public' AND table_name='products' AND column_name='sku'
                """, Integer.class)).isZero();
        assertThat(database.queryForObject("SELECT to_regclass('uk_products_seller_sku_normalized')::text", String.class)).isNull();
    }

    private static Map<String, Object> productRow() {
        return jdbc.queryForMap("SELECT id,seller_id,name,description,price,category,stock_quantity,cover_image_url,created_at,updated_at,ai_ingestion_status FROM products WHERE id=?", productId);
    }

    private static Map<String, Object> embeddingRow() {
        return jdbc.queryForMap("SELECT product_id,seller_id,embedding::text,content_hash,content,model_version,created_at,updated_at FROM product_embeddings WHERE product_id=?", productId);
    }

    private static Map<String, Object> receiptRow() {
        return jdbc.queryForMap("SELECT seller_id,fingerprint,imported_count,created_at FROM product_import_receipts WHERE seller_id=?", sellerId);
    }

    private static FluentConfiguration configuration(PostgreSQLContainer<?> database) {
        return Flyway.configure().dataSource(database.getJdbcUrl(), database.getUsername(), database.getPassword())
                .executeInTransaction(false).configuration(Map.of("flyway.postgresql.transactional.lock", "false"));
    }
}
