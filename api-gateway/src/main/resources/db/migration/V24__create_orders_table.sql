-- Migration V24: Create Orders and Order Items with Idempotency, Stock Management and Discount Support

CREATE TABLE orders (
    id                 UUID           PRIMARY KEY DEFAULT gen_random_uuid(),
    order_number       BIGINT         GENERATED ALWAYS AS IDENTITY UNIQUE,
    seller_id          UUID           NOT NULL REFERENCES sellers(id) ON DELETE RESTRICT,
    conversation_id    UUID           REFERENCES conversations(id) ON DELETE SET NULL,
    idempotency_key    VARCHAR(64)    NOT NULL,

    -- Customer & Delivery
    customer_name      VARCHAR(150)   NOT NULL,
    customer_phone     VARCHAR(30)    NOT NULL,
    shipping_city      VARCHAR(100)   NOT NULL,
    shipping_address   TEXT           NOT NULL,

    -- Finance (MAD, Arithmetic verification)
    currency           VARCHAR(10)    NOT NULL DEFAULT 'MAD',
    subtotal_amount    NUMERIC(19, 2) NOT NULL DEFAULT 0.00,
    discount_amount    NUMERIC(19, 2) NOT NULL DEFAULT 0.00,
    total_amount       NUMERIC(19, 2) NOT NULL DEFAULT 0.00,

    -- Status & Timestamps
    status             VARCHAR(30)    NOT NULL DEFAULT 'CONFIRMED',
    created_at         TIMESTAMPTZ    NOT NULL DEFAULT NOW(),
    updated_at         TIMESTAMPTZ    NOT NULL DEFAULT NOW(),

    -- Constraints
    CONSTRAINT ck_orders_status CHECK (
        status IN ('CONFIRMED', 'SHIPPED', 'DELIVERED', 'CANCELLED')
    ),
    CONSTRAINT ck_orders_arithmetic CHECK (
        total_amount = subtotal_amount - discount_amount
    ),
    CONSTRAINT ck_orders_amounts_positive CHECK (
        subtotal_amount >= 0 AND discount_amount >= 0 AND total_amount >= 0
    ),
    CONSTRAINT uk_orders_seller_idempotency UNIQUE (seller_id, idempotency_key)
);

CREATE TABLE order_items (
    id                 UUID           PRIMARY KEY DEFAULT gen_random_uuid(),
    order_id           UUID           NOT NULL REFERENCES orders(id) ON DELETE CASCADE,
    product_id         UUID           REFERENCES products(id) ON DELETE SET NULL,
    product_name       VARCHAR(255)   NOT NULL,
    unit_price         NUMERIC(19, 2) NOT NULL,
    agreed_unit_price  NUMERIC(19, 2) NOT NULL,
    discount_amount    NUMERIC(19, 2) NOT NULL DEFAULT 0.00,
    quantity           INTEGER        NOT NULL DEFAULT 1,
    subtotal           NUMERIC(19, 2) NOT NULL,
    created_at         TIMESTAMPTZ    NOT NULL DEFAULT NOW(),

    CONSTRAINT ck_order_items_qty_positive CHECK (quantity > 0),
    CONSTRAINT ck_order_items_subtotal CHECK (subtotal = agreed_unit_price * quantity)
);

-- Indexes for querying, analytics and customer order history
CREATE INDEX idx_orders_seller_status ON orders(seller_id, status);
CREATE INDEX idx_orders_seller_created_at ON orders(seller_id, created_at DESC);
CREATE INDEX idx_orders_customer_phone ON orders(seller_id, customer_phone);
CREATE INDEX idx_orders_conversation_id ON orders(conversation_id);
CREATE INDEX idx_order_items_order_id ON order_items(order_id);
CREATE INDEX idx_order_items_product_id ON order_items(product_id);
