CREATE EXTENSION IF NOT EXISTS "pgcrypto";

CREATE TABLE products (
    id               UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    seller_id        UUID          NOT NULL,
    name             VARCHAR(255)  NOT NULL,
    description      TEXT          NOT NULL,
    price            NUMERIC(19,2) NOT NULL,
    category         VARCHAR(255)  NOT NULL,
    stock_quantity   INTEGER       NOT NULL,
    created_at       TIMESTAMPTZ   NOT NULL,
    updated_at       TIMESTAMPTZ   NOT NULL
);

CREATE INDEX idx_products_seller_id ON products(seller_id);
