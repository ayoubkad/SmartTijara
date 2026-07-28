-- Supports keyset pagination of READY sessions without scanning seller PII or password hashes.
-- CONCURRENTLY keeps new registrations and webhook status updates available while
-- the index is built on an existing large seller table.
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_sellers_whatsapp_status_id
    ON sellers (whatsapp_status, id);
