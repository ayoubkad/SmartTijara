package com.smarttijara.product;

import com.smarttijara.storage.CloudinaryMedia;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class ProductMediaStagingRepository {
    private final JdbcTemplate jdbc;

    public void insert(UUID sellerId, CloudinaryMedia.SignedUpload upload) {
        if (upload == null) {
            return;
        }
        insertBatch(sellerId, List.of(upload));
    }

    public void insertBatch(UUID sellerId, List<CloudinaryMedia.SignedUpload> uploads) {
        if (uploads == null || uploads.isEmpty()) {
            return;
        }
        String[] publicIds = uploads.stream().map(CloudinaryMedia.SignedUpload::publicId).toArray(String[]::new);
        String[] resourceTypes = uploads.stream().map(CloudinaryMedia.SignedUpload::resourceType).toArray(String[]::new);
        jdbc.update("""
                INSERT INTO product_media_staging(public_id, seller_id, resource_type, expires_at)
                SELECT p.public_id, ?, p.resource_type, now() + interval '2 hours'
                FROM unnest(?::varchar[], ?::varchar[]) AS p(public_id, resource_type)
                """, ps -> {
            ps.setObject(1, sellerId);
            ps.setArray(2, ps.getConnection().createArrayOf("varchar", publicIds));
            ps.setArray(3, ps.getConnection().createArrayOf("varchar", resourceTypes));
        });
    }

    public Map<String, String> findOwnedUnexpiredBatch(UUID sellerId, Collection<String> publicIds) {
        if (publicIds == null || publicIds.isEmpty()) {
            return Map.of();
        }
        String[] ids = publicIds.stream().distinct().toArray(String[]::new);
        Map<String, String> result = new LinkedHashMap<>();
        jdbc.query("""
                SELECT public_id, resource_type
                FROM product_media_staging
                WHERE seller_id=? AND public_id = ANY(?) AND expires_at > now()
                """, ps -> {
            ps.setObject(1, sellerId);
            ps.setArray(2, ps.getConnection().createArrayOf("varchar", ids));
        }, row -> {
            result.put(row.getString("public_id"), row.getString("resource_type"));
        });
        return Map.copyOf(result);
    }

    public void deleteBatch(Collection<String> publicIds) {
        if (publicIds == null || publicIds.isEmpty()) {
            return;
        }
        String[] ids = publicIds.stream().distinct().toArray(String[]::new);
        jdbc.update("DELETE FROM product_media_staging WHERE public_id = ANY(?)", ps ->
                ps.setArray(1, ps.getConnection().createArrayOf("varchar", ids)));
    }

    public void deleteOwned(UUID sellerId, String publicId) {
        jdbc.update("DELETE FROM product_media_staging WHERE public_id=? AND seller_id=?", publicId, sellerId);
    }

    public int reapExpired() {
        return jdbc.update("""
                WITH expired AS (
                    DELETE FROM product_media_staging
                    WHERE expires_at < now()
                    RETURNING public_id, resource_type, seller_id
                )
                INSERT INTO product_media_deletions(public_id, resource_type, seller_id)
                SELECT public_id, resource_type, seller_id FROM expired e
                WHERE NOT EXISTS (SELECT 1 FROM product_media m WHERE m.public_id = e.public_id)
                ON CONFLICT (public_id, resource_type) DO NOTHING
                """);
    }
}
