CREATE TABLE conversations (
    id             UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    seller_id      UUID         NOT NULL REFERENCES sellers(id) ON DELETE CASCADE,
    customer_phone VARCHAR(20)  NOT NULL,
    customer_name  VARCHAR(100),
    last_message   TEXT,
    status         VARCHAR(20)  NOT NULL DEFAULT 'AI_HANDLING',
    priority_score INTEGER      NOT NULL DEFAULT 0,
    last_activity  TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at     TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT ck_conversations_status CHECK (
        status IN ('REQUIRES_ATTENTION', 'HOT_LEAD', 'AI_HANDLING', 'HUMAN_TAKEN', 'RESOLVED')
    )
);

CREATE UNIQUE INDEX uk_conversations_seller_phone
    ON conversations(seller_id, customer_phone);

CREATE INDEX idx_conversations_seller_status
    ON conversations(seller_id, status);

CREATE INDEX idx_conversations_seller_last_activity
    ON conversations(seller_id, last_activity DESC);
