-- Provider credentials are separate from merchant authentication and retained ownership prevents cross-tenant reconnects.
CREATE TABLE seller_integrations (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    seller_id UUID NOT NULL REFERENCES sellers(id) ON DELETE CASCADE,
    provider VARCHAR(20) NOT NULL CHECK (provider = 'INSTAGRAM'),
    provider_account_id VARCHAR(80) NOT NULL,
    username VARCHAR(100),
    account_type VARCHAR(32),
    token_ciphertext TEXT,
    token_expires_at TIMESTAMPTZ,
    scopes TEXT NOT NULL DEFAULT '',
    status VARCHAR(32) NOT NULL CHECK (status IN ('CONNECTED','TOKEN_EXPIRED','PERMISSION_REVOKED','DISCONNECTED','ERROR')),
    revision BIGINT NOT NULL DEFAULT 0,
    connection_generation BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE (seller_id, provider),
    UNIQUE (provider, provider_account_id),
    UNIQUE (id, seller_id)
);
CREATE INDEX idx_integrations_renewal ON seller_integrations(token_expires_at) WHERE status = 'CONNECTED';

-- Store only normalized messaging data, never complete signed payloads or credentials.
CREATE TABLE provider_webhook_inbox (
    id BIGSERIAL PRIMARY KEY,
    integration_id UUID NOT NULL REFERENCES seller_integrations(id) ON DELETE CASCADE,
    integration_generation BIGINT NOT NULL,
    provider_message_id VARCHAR(512) NOT NULL,
    sender_id VARCHAR(80) NOT NULL,
    content TEXT NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL,
    attempts INTEGER NOT NULL DEFAULT 0,
    status VARCHAR(20) NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING','PROCESSED','IGNORED','FAILED')),
    available_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE (integration_id, provider_message_id)
);
CREATE INDEX idx_provider_inbox_pending ON provider_webhook_inbox(available_at, id) WHERE status='PENDING';
