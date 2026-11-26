ALTER TABLE provider_webhook_inbox ADD COLUMN attachment_descriptors JSONB;
ALTER TABLE provider_webhook_inbox ADD CONSTRAINT ck_provider_inbox_attachments
    CHECK (attachment_descriptors IS NULL OR (jsonb_typeof(attachment_descriptors) = 'array'
        AND jsonb_array_length(attachment_descriptors) <= 20));

CREATE TABLE conversation_message_attachments (
    id UUID PRIMARY KEY,
    message_id BIGINT NOT NULL REFERENCES conversation_messages(id) ON DELETE CASCADE,
    position INTEGER NOT NULL CHECK (position BETWEEN 0 AND 19),
    provider_type VARCHAR(40) NOT NULL,
    media_type VARCHAR(20),
    status VARCHAR(20) NOT NULL CHECK (status IN ('PENDING','PROCESSING','READY','UNSUPPORTED','FAILED','EXPIRED')),
    source_locator TEXT,
    storage_ref VARCHAR(1024),
    mime_type VARCHAR(100),
    size_bytes BIGINT CHECK (size_bytes > 0),
    failure_reason VARCHAR(64),
    revision BIGINT NOT NULL DEFAULT 1 CHECK (revision > 0),
    lease_owner UUID,
    lease_until TIMESTAMPTZ,
    attempt_count INTEGER NOT NULL DEFAULT 0 CHECK (attempt_count >= 0),
    available_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at TIMESTAMPTZ,
    product_id UUID,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (message_id, position),
    CHECK ((status = 'PROCESSING' AND lease_owner IS NOT NULL AND lease_until IS NOT NULL)
        OR (status <> 'PROCESSING' AND lease_owner IS NULL AND lease_until IS NULL)),
    CHECK (status <> 'READY' OR storage_ref IS NOT NULL)
);
CREATE INDEX idx_conversation_attachments_pending ON conversation_message_attachments(available_at, id)
    WHERE status IN ('PENDING','PROCESSING');
CREATE INDEX idx_conversation_attachments_expiry ON conversation_message_attachments(expires_at)
    WHERE status = 'READY';

CREATE TABLE conversation_media_deletions (
    storage_ref VARCHAR(1024) PRIMARY KEY,
    available_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    lease_owner UUID,
    attempt_count INTEGER NOT NULL DEFAULT 0 CHECK (attempt_count >= 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_conversation_media_deletions_available ON conversation_media_deletions(available_at);

CREATE FUNCTION enqueue_conversation_media_deletion() RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.product_id IS NULL AND OLD.storage_ref IS NOT NULL THEN
        INSERT INTO conversation_media_deletions(storage_ref) VALUES (OLD.storage_ref)
        ON CONFLICT (storage_ref) DO NOTHING;
    END IF;
    RETURN OLD;
END;
$$;

CREATE TRIGGER trg_conversation_media_deletion AFTER DELETE ON conversation_message_attachments
    FOR EACH ROW EXECUTE FUNCTION enqueue_conversation_media_deletion();
