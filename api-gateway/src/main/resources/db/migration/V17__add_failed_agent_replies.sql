CREATE TABLE failed_agent_replies (
    id BIGSERIAL PRIMARY KEY,
    seller_id UUID NOT NULL,
    phone VARCHAR(255) NOT NULL,
    agent_reply TEXT NOT NULL,
    error_reason TEXT,
    created_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP NOT NULL,
    resolved BOOLEAN DEFAULT FALSE NOT NULL
);

CREATE INDEX idx_failed_agent_replies_unresolved ON failed_agent_replies (resolved) WHERE resolved = false;
