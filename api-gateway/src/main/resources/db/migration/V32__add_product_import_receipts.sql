-- Products have no SKU/business key and imports generate fresh product UUIDs.
-- A receipt is the durable retry barrier; it commits/rolls back with the products.
-- Redis cannot atomically commit a receipt with PostgreSQL product persistence.
CREATE TABLE product_import_receipts (
    seller_id       UUID        NOT NULL REFERENCES sellers(id) ON DELETE CASCADE,
    fingerprint     CHAR(64)    NOT NULL,
    imported_count  INTEGER     NOT NULL CHECK (imported_count > 0),
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (seller_id, fingerprint)
);
