ALTER TABLE products
    ADD COLUMN ai_ingestion_status      VARCHAR(20)  NOT NULL DEFAULT 'PENDING',
    ADD COLUMN ai_ingestion_attempts    INTEGER      NOT NULL DEFAULT 0,
    ADD COLUMN ai_ingestion_last_error  TEXT,
    ADD COLUMN ai_ingestion_updated_at  TIMESTAMPTZ;

-- Partial index: we only ever query non-SUCCESS rows for reconciliation.
-- This keeps the index tiny even at millions of products.
CREATE INDEX idx_products_ai_status_pending
    ON products(ai_ingestion_updated_at)
    WHERE ai_ingestion_status <> 'SUCCESS';
