package com.smarttijara.product;

import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** The uniqueness barrier is part of the same transaction as product persistence. */
@Repository
@RequiredArgsConstructor
public class ProductImportReceiptRepository {

    private final JdbcTemplate jdbcTemplate;

    public boolean claim(UUID sellerId, String fingerprint, int importedCount) {
        return jdbcTemplate.update("""
                INSERT INTO product_import_receipts(seller_id, fingerprint, imported_count)
                VALUES (?, ?, ?)
                ON CONFLICT (seller_id, fingerprint) DO NOTHING
                """, sellerId, fingerprint, importedCount) == 1;
    }
}
