package com.smarttijara.product;

import static org.assertj.core.api.Assertions.assertThat;

import com.smarttijara.storage.CloudinaryMedia;
import com.smarttijara.testsupport.PgVectorPostgresContainer;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class ProductMediaStagingPostgresTest {
    @Container static final PostgreSQLContainer<?> postgres = PgVectorPostgresContainer.create();
    private static JdbcTemplate jdbc;
    private static ProductMediaStagingRepository staging;
    private static UUID sellerA;
    private static UUID sellerB;

    @BeforeAll
    static void migrate() {
        Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .executeInTransaction(false)
                .configuration(Map.of("flyway.postgresql.transactional.lock", "false"))
                .load()
                .migrate();
        jdbc = new JdbcTemplate(new DriverManagerDataSource(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
        staging = new ProductMediaStagingRepository(jdbc);
        sellerA = UUID.randomUUID();
        sellerB = UUID.randomUUID();
        jdbc.update("INSERT INTO sellers(id,name,email,password,created_at,updated_at) VALUES (?,'Seller A',?,'pw',now(),now())",
                sellerA, sellerA + "@example.test");
        jdbc.update("INSERT INTO sellers(id,name,email,password,created_at,updated_at) VALUES (?,'Seller B',?,'pw',now(),now())",
                sellerB, sellerB + "@example.test");
    }

    @Test
    void insertsQueriesAndDeletesStagingEntriesInBatchWithTenantIsolation() {
        String img1 = "smarttijara/products/" + sellerA + "/batchimg1";
        String img2 = "smarttijara/products/" + sellerA + "/batchimg2";
        String vid1 = "smarttijara/products/" + sellerA + "/batchvid1";
        String expired = "smarttijara/products/" + sellerA + "/expired1";
        String otherSellerImg = "smarttijara/products/" + sellerB + "/other1";

        staging.insertBatch(sellerA, List.of(
                signed(img1, "image"),
                signed(img2, "image"),
                signed(vid1, "video")));
        jdbc.update("""
                INSERT INTO product_media_staging(public_id, seller_id, resource_type, expires_at)
                VALUES (?, ?, 'image', now() - interval '1 minute')
                """, expired, sellerA);
        staging.insert(sellerB, signed(otherSellerImg, "image"));

        Map<String, String> ownedA = staging.findOwnedUnexpiredBatch(
                sellerA, List.of(img1, img2, vid1, expired, otherSellerImg));
        assertThat(ownedA)
                .containsExactlyInAnyOrderEntriesOf(Map.of(img1, "image", img2, "image", vid1, "video"));

        Map<String, String> ownedB = staging.findOwnedUnexpiredBatch(
                sellerB, List.of(img1, otherSellerImg));
        assertThat(ownedB).containsExactlyEntriesOf(Map.of(otherSellerImg, "image"));

        staging.deleteBatch(List.of(img1, vid1));
        assertThat(staging.findOwnedUnexpiredBatch(sellerA, List.of(img1, img2, vid1)))
                .containsExactlyEntriesOf(Map.of(img2, "image"));
    }

    private static CloudinaryMedia.SignedUpload signed(String publicId, String resourceType) {
        return new CloudinaryMedia.SignedUpload(
                "demo", "key", 1L, "sig", "smarttijara/products/demo", publicId,
                resourceType, List.of("jpg"), "f_jpg", 10_000_000L, null);
    }
}
