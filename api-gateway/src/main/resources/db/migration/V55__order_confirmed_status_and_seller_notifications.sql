-- 1. Support ORDER_CONFIRMED status on conversations
ALTER TABLE conversations DROP CONSTRAINT IF EXISTS ck_conversations_status;
ALTER TABLE conversations ADD CONSTRAINT ck_conversations_status CHECK (
    status IN ('REQUIRES_ATTENTION', 'HOT_LEAD', 'AI_HANDLING', 'ORDER_CONFIRMED', 'HUMAN_TAKEN', 'RESOLVED')
);

-- 2. Persistent, tenant-scoped real-time seller notifications
CREATE TABLE IF NOT EXISTS seller_notifications (
    id            UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    seller_id     UUID         NOT NULL REFERENCES sellers(id) ON DELETE CASCADE,
    type          VARCHAR(32)  NOT NULL CHECK (type IN ('ORDER_CONFIRMED', 'URGENT_ESCALATION', 'LOW_STOCK')),
    title         VARCHAR(180) NOT NULL,
    body          TEXT         NOT NULL,
    reference_id  VARCHAR(64),
    channel       VARCHAR(24),
    metadata_json TEXT,
    is_read       BOOLEAN      NOT NULL DEFAULT FALSE,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_seller_notifications_seller_created
    ON seller_notifications(seller_id, created_at DESC, id DESC);

CREATE INDEX IF NOT EXISTS idx_seller_notifications_seller_unread
    ON seller_notifications(seller_id, is_read, created_at DESC)
    WHERE is_read = FALSE;
