ALTER TABLE orders ADD COLUMN version BIGINT NOT NULL DEFAULT 0;
ALTER TABLE orders ADD CONSTRAINT uk_orders_seller_id UNIQUE (seller_id, id);
CREATE TABLE order_amendments (
    id UUID PRIMARY KEY,
    seller_id UUID NOT NULL REFERENCES sellers(id),
    order_id UUID NOT NULL,
    amendment_key VARCHAR(64) NOT NULL,
    message_id VARCHAR(255) NOT NULL,
    previous_order_version BIGINT NOT NULL,
    resulting_order_version BIGINT NOT NULL,
    items_diff JSONB NOT NULL,
    delivery_diff JSONB NOT NULL,
    previous_total NUMERIC(19,2) NOT NULL,
    new_total NUMERIC(19,2) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT fk_amendment_tenant_order FOREIGN KEY (seller_id, order_id) REFERENCES orders(seller_id, id),
    CONSTRAINT uk_amendment_request UNIQUE (seller_id, order_id, amendment_key)
);
CREATE INDEX idx_amendments_seller_created ON order_amendments(seller_id, created_at);
