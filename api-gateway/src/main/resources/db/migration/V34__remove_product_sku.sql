-- V33 may already be applied: remove the retired business reference additively.
-- Product UUIDs, owners, catalog fields, images, embeddings and import receipts stay intact.
DROP INDEX IF EXISTS uk_products_seller_sku_normalized;
ALTER TABLE products DROP COLUMN IF EXISTS sku;
