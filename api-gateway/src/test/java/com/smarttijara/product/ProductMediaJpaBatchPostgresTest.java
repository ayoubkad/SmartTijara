package com.smarttijara.product;

import static com.smarttijara.testsupport.PgVectorPostgresContainer.create;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.cloudinary.Cloudinary;
import com.cloudinary.Uploader;
import com.cloudinary.utils.ObjectUtils;
import com.smarttijara.storage.CloudinaryMedia;
import com.smarttijara.storage.CloudinaryStorageServiceImpl;
import com.smarttijara.testsupport.TestFlywayPostgresConfiguration;
import jakarta.persistence.EntityManagerFactory;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@DataJpaTest
@Testcontainers
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({
        TestFlywayPostgresConfiguration.class,
        ProductMediaStagingRepository.class,
        ProductMediaDeletionService.class,
        ProductMediaService.class,
        ProductService.class,
        ProductMediaJpaBatchPostgresTest.JpaTestConfig.class
})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class ProductMediaJpaBatchPostgresTest {

    @Container static final PostgreSQLContainer<?> postgres = create();

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.jpa.properties.hibernate.generate_statistics", () -> "true");
    }

    @TestConfiguration
    static class JpaTestConfig {
        @Bean
        Cloudinary rawCloudinary() {
            return new Cloudinary(ObjectUtils.asMap(
                    "cloud_name", "demo", "api_key", "1234567890", "api_secret", "synthetic-secret"));
        }

        @Bean
        CloudinaryStorageServiceImpl imageStorageService(Cloudinary rawCloudinary) {
            return new CloudinaryStorageServiceImpl(rawCloudinary);
        }
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManagerFactory entityManagerFactory;
    @Autowired ProductService productService;
    @Autowired ProductMediaStagingRepository staging;
    @Autowired Cloudinary rawCloudinary;
    @MockBean RedisStreamProducer redisStreamProducer;
    @MockBean ProductCsvImportAnalyzer csvImportAnalyzer;
    @MockBean ProductImportReceiptRepository importReceiptRepository;

    private UUID sellerId;

    @BeforeEach
    void seedSeller() {
        sellerId = UUID.randomUUID();
        jdbc.update(
                "INSERT INTO sellers(id,name,email,password,created_at,updated_at) VALUES (?,'Batch Seller',?,'pw',now(),now())",
                sellerId, sellerId + "@example.test");
    }

    @Test
    void persistsNewMediaWithoutMergeSelectsAndDiffsSwapsCyclesAndDeletesCleanly() {
        Statistics stats = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        stats.setStatisticsEnabled(true);

        String img1 = "smarttijara/products/" + sellerId + "/img01aaaa";
        String img2 = "smarttijara/products/" + sellerId + "/img02bbbb";
        String img3 = "smarttijara/products/" + sellerId + "/img03cccc";
        String img4 = "smarttijara/products/" + sellerId + "/img04dddd";
        staging.insertBatch(sellerId, List.of(
                signed(img1), signed(img2), signed(img3), signed(img4)));

        stats.clear();
        ProductDTOs.ProductResponse created = productService.createProduct(sellerId, new ProductDTOs.CreateProductRequest(
                "Kaftan", "Handmade", new BigDecimal("299.00"), "Apparel", 10, List.of(
                        signedInput(img1, 0, true),
                        signedInput(img2, 1, false),
                        signedInput(img3, 2, false))), null);

        assertThat(created.images()).hasSize(3);
        assertThat(created.coverImageUrl()).contains(img1);
        // Persistable<UUID> avoids em.merge() SELECT-before-INSERT for ProductMedia rows
        assertThat(stats.getEntityLoadCount()).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM product_media_deletions WHERE seller_id=?", Integer.class, sellerId))
                .isZero();

        // Rotate all 3 positions (0->1, 1->2, 2->0) and change cover to img3
        ProductDTOs.ProductResponse rotated = productService.updateProduct(sellerId, created.id(), new ProductDTOs.UpdateProductRequest(
                "Kaftan", "Handmade", new BigDecimal("299.00"), "Apparel", 10, List.of(
                        new ProductDTOs.ProductMediaInput(img3, "image", 0, true),
                        new ProductDTOs.ProductMediaInput(img1, "image", 1, false),
                        new ProductDTOs.ProductMediaInput(img2, "image", 2, false))), null);

        assertThat(rotated.coverImageUrl()).contains(img3);
        assertThat(rotated.images()).extracting(ProductDTOs.ProductMediaItem::publicId)
                .containsExactly(img3, img1, img2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM product_media_deletions WHERE seller_id=?", Integer.class, sellerId))
                .isZero();

        // Remove img2 and add img4 at slot 2
        ProductDTOs.ProductResponse replaced = productService.updateProduct(sellerId, created.id(), new ProductDTOs.UpdateProductRequest(
                "Kaftan", "Handmade", new BigDecimal("319.00"), "Apparel", 8, List.of(
                        new ProductDTOs.ProductMediaInput(img3, "image", 0, true),
                        new ProductDTOs.ProductMediaInput(img1, "image", 1, false),
                        signedInput(img4, 2, false))), null);

        assertThat(replaced.images()).extracting(ProductDTOs.ProductMediaItem::publicId)
                .containsExactly(img3, img1, img4);
        assertThat(jdbc.queryForList(
                "SELECT public_id FROM product_media_deletions WHERE seller_id=?", String.class, sellerId))
                .containsExactly(img2);

        // Drop img4 (leaving 2 images) and then swap 0 <-> 1 using free slot 2 with zero deletions
        productService.updateProduct(sellerId, created.id(), new ProductDTOs.UpdateProductRequest(
                "Kaftan", "Handmade", new BigDecimal("319.00"), "Apparel", 8, List.of(
                        new ProductDTOs.ProductMediaInput(img3, "image", 0, true),
                        new ProductDTOs.ProductMediaInput(img1, "image", 1, false))), null);
        ProductDTOs.ProductResponse swappedTwo = productService.updateProduct(sellerId, created.id(), new ProductDTOs.UpdateProductRequest(
                "Kaftan", "Handmade", new BigDecimal("319.00"), "Apparel", 8, List.of(
                        new ProductDTOs.ProductMediaInput(img1, "image", 0, true),
                        new ProductDTOs.ProductMediaInput(img3, "image", 1, false))), null);
        assertThat(swappedTwo.images()).extracting(ProductDTOs.ProductMediaItem::publicId)
                .containsExactly(img1, img3);
        assertThat(jdbc.queryForList(
                "SELECT public_id FROM product_media_deletions WHERE seller_id=?", String.class, sellerId))
                .containsExactlyInAnyOrder(img2, img4);

        // Metadata-only update (media == null) preserves existing media in response
        ProductDTOs.ProductResponse metadataOnly = productService.updateProduct(sellerId, created.id(), new ProductDTOs.UpdateProductRequest(
                "Kaftan Updated", "Handmade", new BigDecimal("329.00"), "Apparel", 7, null), null);
        assertThat(metadataOnly.images()).extracting(ProductDTOs.ProductMediaItem::publicId)
                .containsExactly(img1, img3);
    }

    private ProductDTOs.ProductMediaInput signedInput(String publicId, int pos, boolean cover) {
        long version = 1732000100L + pos;
        String sig = rawCloudinary.apiSignRequest(
                Map.of("public_id", publicId, "version", String.valueOf(version)), "synthetic-secret");
        return new ProductDTOs.ProductMediaInput(publicId, "image", pos, cover, version, sig, "webp", 50_000L, 1080, 1080);
    }

    private static CloudinaryMedia.SignedUpload signed(String publicId) {
        return new CloudinaryMedia.SignedUpload(
                "demo", "key", 1L, "sig", "smarttijara/products/demo", publicId,
                "image", List.of("jpg", "png", "webp"), "f_jpg", 10_000_000L, null);
    }
}
