-- Authentication metadata only. Existing integration UUIDs and all history are retained.
ALTER TABLE seller_integrations
    ADD COLUMN connection_mode VARCHAR(24) NOT NULL DEFAULT 'INSTAGRAM_LOGIN'
        CHECK (connection_mode IN ('INSTAGRAM_LOGIN','UNIFIED_LOGIN')),
    ADD COLUMN token_non_expiring BOOLEAN NOT NULL DEFAULT FALSE,
    ADD CONSTRAINT ck_instagram_non_expiring CHECK (NOT token_non_expiring OR connection_mode='UNIFIED_LOGIN');

ALTER TABLE provider_webhook_inbox ADD COLUMN source_connection_mode VARCHAR(24) NOT NULL DEFAULT 'INSTAGRAM_LOGIN'
    CHECK (source_connection_mode IN ('INSTAGRAM_LOGIN','UNIFIED_LOGIN'));

-- A staged BISU never replaces the working credential until explicit activation.
-- The legacy snapshot survives activation, failure, disconnect, and rollback.
CREATE TABLE instagram_unified_migrations (
    integration_id UUID PRIMARY KEY REFERENCES seller_integrations(id),
    token_ciphertext TEXT NOT NULL,
    token_expires_at TIMESTAMPTZ,
    token_non_expiring BOOLEAN NOT NULL DEFAULT FALSE,
    token_type VARCHAR(48) NOT NULL DEFAULT 'BUSINESS_INTEGRATION_SYSTEM_USER',
    client_business_id VARCHAR(80) NOT NULL,
    meta_app_id VARCHAR(80) NOT NULL DEFAULT '',
    oauth_config_id VARCHAR(80) NOT NULL DEFAULT '',
    scopes TEXT NOT NULL,
    username VARCHAR(100),
    account_type VARCHAR(32),
    status VARCHAR(24) NOT NULL CHECK (status IN ('UNIFIED_PENDING','UNIFIED_VERIFIED','UNIFIED_ACTIVE','MIGRATION_FAILED')),
    identity_verified BOOLEAN NOT NULL DEFAULT FALSE,
    webhook_verified_at TIMESTAMPTZ,
    failure VARCHAR(64),
    legacy_token_ciphertext TEXT,
    legacy_token_expires_at TIMESTAMPTZ,
    legacy_scopes TEXT,
    legacy_status VARCHAR(32),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CHECK (token_expires_at IS NOT NULL OR token_non_expiring)
);

-- Retain the selected source for every event-time interval, including rollback.
-- Writes serialize on seller_integrations; provider message IDs are never rewritten.
CREATE TABLE instagram_connection_epochs (
    integration_id UUID NOT NULL REFERENCES seller_integrations(id),
    starts_at TIMESTAMPTZ NOT NULL,
    ends_at TIMESTAMPTZ,
    connection_mode VARCHAR(24) NOT NULL CHECK (connection_mode IN ('INSTAGRAM_LOGIN','UNIFIED_LOGIN')),
    PRIMARY KEY(integration_id,starts_at),
    CHECK (ends_at IS NULL OR ends_at>starts_at)
);
CREATE UNIQUE INDEX uq_instagram_open_epoch ON instagram_connection_epochs(integration_id) WHERE ends_at IS NULL;
