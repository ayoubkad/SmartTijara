package com.smarttijara.product;

import com.smarttijara.storage.ImageStorageService;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
@Slf4j
public class ProductMediaDeletionService {
    private final JdbcTemplate jdbc;
    private final ImageStorageService imageStorageService;
    private final ProductMediaStagingRepository staging;

    public void enqueue(UUID sellerId, String publicId, String resourceType) {
        if (sellerId == null || !org.springframework.util.StringUtils.hasText(publicId)) {
            return;
        }
        jdbc.update("""
                INSERT INTO product_media_deletions(public_id, resource_type, seller_id)
                VALUES (?, ?, ?)
                ON CONFLICT (public_id, resource_type) DO NOTHING
                """, publicId, resourceType, sellerId);
    }

    @Scheduled(fixedDelayString = "${smarttijara.products.media-purge-ms:5000}")
    public void purge() {
        try {
            staging.reapExpired();
            List<Job> jobs = claim();
            for (Job job : jobs) {
                purgeOne(job);
            }
        } catch (RuntimeException failure) {
            log.warn("product_media_purge_failed reason={}", failure.getClass().getSimpleName());
        }
    }

    private List<Job> claim() {
        UUID owner = UUID.randomUUID();
        return jdbc.query("""
                WITH candidate AS (
                    SELECT public_id, resource_type FROM product_media_deletions
                    WHERE available_at <= now() AND (lease_until IS NULL OR lease_until <= now())
                    ORDER BY available_at
                    FOR UPDATE SKIP LOCKED
                    LIMIT 20
                )
                UPDATE product_media_deletions d
                SET lease_owner=?, lease_until=now() + interval '2 minutes', attempt_count=attempt_count + 1
                FROM candidate c
                WHERE d.public_id=c.public_id AND d.resource_type=c.resource_type
                RETURNING d.public_id, d.resource_type, d.attempt_count, d.seller_id
                """, (row, index) -> new Job(row.getString("public_id"), row.getString("resource_type"),
                        row.getInt("attempt_count"), row.getObject("seller_id", UUID.class), owner), owner);
    }

    private void purgeOne(Job job) {
        try {
            Boolean referenced = jdbc.queryForObject(
                    "SELECT EXISTS(SELECT 1 FROM product_media WHERE public_id=?)", Boolean.class, job.publicId());
            if (Boolean.TRUE.equals(referenced)) {
                release(job, true, null);
                return;
            }
            imageStorageService.destroyAsset(job.publicId(), job.resourceType());
            release(job, true, null);
        } catch (RuntimeException failure) {
            release(job, false, failure.getClass().getSimpleName());
            log.warn("product_media_destroy_failed resourceType={} attempt={}", job.resourceType(), job.attempt());
        }
    }

    private void release(Job job, boolean done, String error) {
        if (done) {
            jdbc.update("""
                    DELETE FROM product_media_deletions
                    WHERE public_id=? AND resource_type=? AND lease_owner=?
                    """, job.publicId(), job.resourceType(), job.owner());
            return;
        }
        int minutes = Math.min(60, 1 << Math.min(job.attempt(), 6));
        jdbc.update("""
                UPDATE product_media_deletions
                SET lease_owner=NULL, lease_until=NULL, available_at=now() + (? * interval '1 minute'), last_error=?
                WHERE public_id=? AND resource_type=? AND lease_owner=?
                """, minutes, error, job.publicId(), job.resourceType(), job.owner());
    }

    private record Job(String publicId, String resourceType, int attempt, UUID sellerId, UUID owner) {}
}
