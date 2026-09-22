-- Phase 1.1: Remove redundant orders.customer_id column.
-- Canonical buyer identity is seller_id + conversation_id.
-- Preserves orders.conversation_id, idx_orders_seller_conversation_id, and delivery contact columns.

ALTER TABLE orders DROP CONSTRAINT IF EXISTS fk_orders_customer;

DROP INDEX IF EXISTS idx_orders_seller_customer_id;

ALTER TABLE orders DROP COLUMN IF EXISTS customer_id;
