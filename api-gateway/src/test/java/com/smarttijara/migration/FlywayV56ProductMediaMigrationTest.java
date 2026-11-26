package com.smarttijara.migration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.smarttijara.testsupport.PgVectorPostgresContainer;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class FlywayV56ProductMediaMigrationTest {
    @Container static final PostgreSQLContainer<?> postgres = PgVectorPostgresContainer.create();
    private static JdbcTemplate jdbc;
    private static UUID seller;
    private static UUID cloudProduct;
    private static UUID externalProduct;

    @BeforeAll
    static void upgradeFromV55() {
        configuration().target("55").load().migrate();
        jdbc = new JdbcTemplate(new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
        seller = UUID.randomUUID();
        cloudProduct = UUID.randomUUID();
        externalProduct = UUID.randomUUID();
        jdbc.update("INSERT INTO sellers(id,name,email,password,created_at,updated_at) VALUES (?,'Media migration',?,'test',now(),now())",
                seller, seller + "@example.test");
        String cloudUrl = "https://res.cloudinary.com/demo/image/upload/v1/smarttijara/products/" + seller + "/cover_legacy.jpg";
        insertProduct(cloudProduct, cloudUrl);
        insertProduct(externalProduct, "https://cdn.example.test/catalog/scarf.png");
        configuration().load().migrate();
    }

    @Test
    void backfillsCloudinaryPublicIdsAndKeepsExternalCovers() {
        Map<String, Object> cloud = jdbc.queryForMap(
                "SELECT public_id, position, is_cover, media_type FROM product_media WHERE product_id=?", cloudProduct);
        assertThat(cloud)
                .containsEntry("public_id", "smarttijara/products/" + seller + "/cover_legacy")
                .containsEntry("position", 0)
                .containsEntry("is_cover", true)
                .containsEntry("media_type", "image");
        assertThat(jdbc.queryForObject("SELECT public_id FROM product_media WHERE product_id=?", String.class, externalProduct)).isNull();
        assertThat(jdbc.queryForObject(
                "SELECT character_maximum_length FROM information_schema.columns WHERE table_name='products' AND column_name='cover_image_url'",
                Integer.class)).isEqualTo(2000);
    }

    @Test
    void deleteEnqueuesCloudinaryCleanupAndRejectsInvalidVideo() {
        UUID product = UUID.randomUUID();
        insertProduct(product, null);
        String publicId = "smarttijara/products/" + seller + "/fresh_asset";
        jdbc.update("""
                INSERT INTO product_media(id,product_id,seller_id,media_type,resource_type,public_id,url,delivery_url,position,is_cover,duration_seconds)
                VALUES (?::uuid,?,?,'image','image',?,'https://res.cloudinary.com/demo/image/upload/a.jpg','https://res.cloudinary.com/demo/image/upload/f_jpg/a.jpg',0,TRUE,NULL)
                """, UUID.randomUUID(), product, seller, publicId);
        jdbc.update("DELETE FROM product_media WHERE product_id=?", product);
        assertThat(jdbc.queryForObject(
                "SELECT resource_type FROM product_media_deletions WHERE public_id=?", String.class, publicId)).isEqualTo("image");
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO product_media(id,product_id,seller_id,media_type,resource_type,public_id,url,delivery_url,position,is_cover,duration_seconds)
                VALUES (?::uuid,?,?,'video','video',?,'https://res.cloudinary.com/demo/video/upload/a.mp4','https://res.cloudinary.com/demo/video/upload/a.mp4',0,FALSE,25.4)
                """, UUID.randomUUID(), product, seller, publicId + "_video"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void enforcesSingleCoverImageAndSingleVideoPerProduct() {
        UUID product = UUID.randomUUID();
        insertProduct(product, null);
        String prefix = "smarttijara/products/" + seller + "/uniq_";
        jdbc.update("""
                INSERT INTO product_media(id,product_id,seller_id,media_type,resource_type,public_id,url,delivery_url,position,is_cover,duration_seconds)
                VALUES (?::uuid,?,?,'image','image',?,'https://res.cloudinary.com/demo/image/upload/c1.jpg','https://res.cloudinary.com/demo/image/upload/f_jpg/c1.jpg',0,TRUE,NULL)
                """, UUID.randomUUID(), product, seller, prefix + "cover1");
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO product_media(id,product_id,seller_id,media_type,resource_type,public_id,url,delivery_url,position,is_cover,duration_seconds)
                VALUES (?::uuid,?,?,'image','image',?,'https://res.cloudinary.com/demo/image/upload/c2.jpg','https://res.cloudinary.com/demo/image/upload/f_jpg/c2.jpg',1,TRUE,NULL)
                """, UUID.randomUUID(), product, seller, prefix + "cover2"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("uq_product_media_cover");
        jdbc.update("""
                INSERT INTO product_media(id,product_id,seller_id,media_type,resource_type,public_id,url,delivery_url,position,is_cover,duration_seconds)
                VALUES (?::uuid,?,?,'video','video',?,'https://res.cloudinary.com/demo/video/upload/v1.mp4','https://res.cloudinary.com/demo/video/upload/v1.mp4',0,FALSE,12.0)
                """, UUID.randomUUID(), product, seller, prefix + "video1");
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO product_media(id,product_id,seller_id,media_type,resource_type,public_id,url,delivery_url,position,is_cover,duration_seconds)
                VALUES (?::uuid,?,?,'video','video',?,'https://res.cloudinary.com/demo/video/upload/v2.mp4','https://res.cloudinary.com/demo/video/upload/v2.mp4',0,FALSE,10.0)
                """, UUID.randomUUID(), product, seller, prefix + "video2"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void whatsAppMessagesCanStoreProductAttachments() {
        UUID conversation = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO conversations(id,seller_id,channel,customer_phone,status,created_at,updated_at)
                VALUES (?,?,'WHATSAPP','212600000056','AI_HANDLING',now(),now())
                """, conversation, seller);
        jdbc.update("""
                INSERT INTO conversation_messages(seller_id,conversation_id,channel,provider_message_id,role,content,occurred_at,
                    delivery_status,source_message_id,ai_epoch)
                VALUES (?,?,'WHATSAPP','wa-media-1','AI','Gallery',now(),'SENT','wa-source-1',1)
                """, seller, conversation);
        Long messageId = jdbc.queryForObject(
                "SELECT id FROM conversation_messages WHERE provider_message_id='wa-media-1'", Long.class);
        jdbc.update("""
                INSERT INTO conversation_message_attachments(id,message_id,position,provider_type,media_type,status,storage_ref,mime_type,size_bytes,thumbnail_url,duration_seconds)
                VALUES (?::uuid,?,0,'video','video','READY','https://res.cloudinary.com/demo/video/upload/a.mp4','video/mp4',1200,'https://res.cloudinary.com/demo/video/upload/so_0,f_jpg/a.jpg',18.5)
                """, UUID.randomUUID(), messageId);
        assertThat(jdbc.queryForObject(
                "SELECT duration_seconds FROM conversation_message_attachments WHERE message_id=?", Double.class, messageId))
                .isEqualTo(18.5);
    }

    private static void insertProduct(UUID productId, String cover) {
        jdbc.update("""
                INSERT INTO products(id,seller_id,name,description,price,category,stock_quantity,cover_image_url,created_at,updated_at)
                VALUES (?,?, 'Legacy', 'Desc', 10, 'General', 1, ?, now(), now())
                """, productId, seller, cover);
    }

    private static FluentConfiguration configuration() {
        return Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .executeInTransaction(false).configuration(Map.of("flyway.postgresql.transactional.lock", "false"));
    }
}
