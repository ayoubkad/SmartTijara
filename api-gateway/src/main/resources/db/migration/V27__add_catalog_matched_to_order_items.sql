-- V27: Add catalog_matched to order_items to track non-catalog/unmatched items safely without dropping
ALTER TABLE order_items ADD COLUMN IF NOT EXISTS catalog_matched BOOLEAN NOT NULL DEFAULT TRUE;
