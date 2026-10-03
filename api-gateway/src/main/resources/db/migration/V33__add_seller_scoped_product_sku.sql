-- Merchant SKU is optional and never replaces the generated product UUID.
-- Existing catalog rows remain unchanged and receive a NULL reference.
ALTER TABLE products ADD COLUMN sku VARCHAR(100);

CREATE UNIQUE INDEX uk_products_seller_sku_normalized
    ON products (seller_id, lower(btrim(sku)))
    WHERE sku IS NOT NULL AND btrim(sku) <> '';
