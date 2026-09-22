-- Orders historically stored delivery-recipient details in customer_* columns.
-- The existing conversations row is SmartTijara's canonical customer record, so its UUID is reused.

ALTER TABLE orders RENAME COLUMN customer_name TO delivery_name;
ALTER TABLE orders RENAME COLUMN customer_phone TO delivery_phone;

ALTER TABLE orders ADD COLUMN customer_id UUID;

-- Safe backfill only: conversation ownership must match the order's seller tenant.
UPDATE orders o
SET customer_id = c.id
FROM conversations c
WHERE o.conversation_id = c.id
  AND o.seller_id = c.seller_id;

DO $$
DECLARE
    unresolved_count BIGINT;
BEGIN
    SELECT COUNT(*) INTO unresolved_count
    FROM orders
    WHERE customer_id IS NULL;

    IF unresolved_count > 0 THEN
        RAISE WARNING 'V28: % historical order(s) have no seller-scoped conversation and remain without customer_id', unresolved_count;
    END IF;
END $$;

ALTER TABLE orders
    ADD CONSTRAINT fk_orders_customer
    FOREIGN KEY (customer_id) REFERENCES conversations(id) ON DELETE SET NULL;

DROP INDEX IF EXISTS idx_orders_customer_phone;
DROP INDEX IF EXISTS idx_orders_conversation_id;

CREATE INDEX idx_orders_seller_customer_id
    ON orders(seller_id, customer_id);

CREATE INDEX idx_orders_seller_conversation_id
    ON orders(seller_id, conversation_id);

COMMENT ON COLUMN orders.customer_id IS
    'Canonical buyer UUID resolved server-side from the seller-scoped conversation; never derived from delivery_phone.';
COMMENT ON COLUMN orders.delivery_phone IS
    'Per-order delivery contact; not a customer identity key.';
