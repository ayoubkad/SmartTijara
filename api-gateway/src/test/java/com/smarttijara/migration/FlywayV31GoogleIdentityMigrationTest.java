package com.smarttijara.migration;

import static com.smarttijara.testsupport.PgVectorPostgresContainer.create;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Runs the real migration chain against PostgreSQL and upgrades existing seller rows. */
@Testcontainers
class FlywayV31GoogleIdentityMigrationTest {

    @Container
    static final PostgreSQLContainer<?> postgres = create();
    private static final UUID EXISTING_SELLER_ID = UUID.randomUUID();
    private static JdbcTemplate jdbc;
    private static Map<String, Object> existingSellerBeforeMigration;

    @BeforeAll
    static void migrateExistingDatabase() {
        flywayConfiguration()
                .target("30").load().migrate();
        jdbc = new JdbcTemplate(new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
        jdbc.update("""
                INSERT INTO sellers (id, name, email, password, personal_phone, whatsapp_status,
                        onboarding_dismissed_at, created_at, updated_at)
                VALUES (?, 'Existing Seller', 'existing@example.com', '$existing-password-hash',
                        '212612345678', 'READY', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, EXISTING_SELLER_ID);
        existingSellerBeforeMigration = existingSellerRow();
        flywayConfiguration()
                .load().migrate();
    }

    @Test
    void migrationPreservesExistingUserTenantPasswordPhoneAndOnboardingData() {
        assertThat(existingSellerRow()).isEqualTo(existingSellerBeforeMigration);
        assertThat(jdbc.queryForObject("SELECT google_subject FROM sellers WHERE id = ?", String.class, EXISTING_SELLER_ID)).isNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sellers WHERE email = 'existing@example.com'", Integer.class)).isEqualTo(1);
    }

    @Test
    void onlyExistingPersonalPhoneAndSmallGoogleIdentityCredentialArePresent() {
        List<String> phoneColumns = jdbc.queryForList("""
                SELECT column_name FROM information_schema.columns
                WHERE table_schema = 'public' AND table_name = 'sellers' AND column_name LIKE '%phone%'
                """, String.class);
        assertThat(phoneColumns).containsExactly("personal_phone");
        assertThat(jdbc.queryForObject("""
                SELECT is_nullable FROM information_schema.columns
                WHERE table_schema = 'public' AND table_name = 'sellers' AND column_name = 'password'
                """, String.class)).isEqualTo("YES");
        assertThat(jdbc.queryForObject("""
                SELECT is_nullable FROM information_schema.columns
                WHERE table_schema = 'public' AND table_name = 'sellers' AND column_name = 'personal_phone'
                """, String.class)).isEqualTo("YES");
    }

    @Test
    void googleOnlyAccountStoresNullPasswordAndNullPhoneWithoutPlaceholderValues() {
        UUID sellerId = UUID.randomUUID();
        insertSeller(sellerId, "google-only@example.com", null, "google-only-subject");

        Map<String, Object> row = jdbc.queryForMap("SELECT password, personal_phone, google_subject FROM sellers WHERE id = ?", sellerId);
        assertThat(row.get("password")).isNull();
        assertThat(row.get("personal_phone")).isNull();
        assertThat(row.get("google_subject")).isEqualTo("google-only-subject");
    }

    @Test
    void googleSubjectUniquenessAndEmailUniquenessPreventDuplicateAccounts() {
        insertSeller(UUID.randomUUID(), "unique-subject@example.com", null, "unique-subject");

        assertThatThrownBy(() -> insertSeller(UUID.randomUUID(), "different-email@example.com", null, "unique-subject"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insertSeller(UUID.randomUUID(), "unique-subject@example.com", null, "different-subject"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sellers WHERE google_subject = 'unique-subject'", Integer.class)).isEqualTo(1);
    }

    @Test
    void passwordAccountsMayHaveNoGoogleLinkButAnAccountMustHaveACredential() {
        insertSeller(UUID.randomUUID(), "password-only-one@example.com", "hash-one", null);
        insertSeller(UUID.randomUUID(), "password-only-two@example.com", "hash-two", null);

        assertThatThrownBy(() -> insertSeller(UUID.randomUUID(), "no-credential@example.com", null, null))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void flywayRecordsV31AndValidatesExistingMigrationChecksums() {
        Flyway flyway = flywayConfiguration().load();
        flyway.validate();
        assertThat(flyway.info().current().getVersion()).isGreaterThanOrEqualTo(MigrationVersion.fromVersion("31"));
        assertThat(jdbc.queryForObject("SELECT success FROM flyway_schema_history WHERE version = '31'", Boolean.class)).isTrue();
    }

    private static Map<String, Object> existingSellerRow() {
        return jdbc.queryForMap("""
                SELECT id, name, email, password, personal_phone, plan, whatsapp_status,
                        onboarding_dismissed_at, created_at, updated_at, version
                FROM sellers WHERE id = ?
                """, EXISTING_SELLER_ID);
    }

    private static FluentConfiguration flywayConfiguration() {
        // Match application-test.yml: concurrent indexes cannot run under Flyway's transaction lock.
        return Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .executeInTransaction(false)
                .configuration(Map.of("flyway.postgresql.transactional.lock", "false"));
    }

    private static void insertSeller(UUID id, String email, String password, String subject) {
        jdbc.update("""
                INSERT INTO sellers (id, name, email, password, google_subject, created_at, updated_at)
                VALUES (?, 'Test Seller', ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, id, email, password, subject);
    }
}
