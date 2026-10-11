-- Keep the existing WhatsApp phone identity and Redis history, adding scoped provider identities.
ALTER TABLE conversations ALTER COLUMN customer_phone DROP NOT NULL;
ALTER TABLE conversations ALTER COLUMN last_message_id TYPE VARCHAR(512);
ALTER TABLE conversations ADD COLUMN channel VARCHAR(20) NOT NULL DEFAULT 'WHATSAPP';
ALTER TABLE conversations ADD COLUMN integration_id UUID;
ALTER TABLE conversations ADD COLUMN provider_external_id VARCHAR(255);
ALTER TABLE conversations ADD COLUMN last_customer_message_at TIMESTAMPTZ;

ALTER TABLE conversations ADD CONSTRAINT ck_conversations_channel_identity CHECK (
    (channel = 'WHATSAPP' AND customer_phone IS NOT NULL AND integration_id IS NULL
        AND provider_external_id IS NULL)
    OR (channel = 'INSTAGRAM' AND customer_phone IS NULL AND integration_id IS NOT NULL
        AND provider_external_id IS NOT NULL AND btrim(provider_external_id) <> '')
);
ALTER TABLE conversations ADD CONSTRAINT uq_conversations_provider_identity
    UNIQUE (seller_id, integration_id, provider_external_id);
ALTER TABLE conversations ADD CONSTRAINT uq_conversations_message_owner
    UNIQUE (id, seller_id, integration_id);
ALTER TABLE conversations ADD CONSTRAINT fk_conversations_integration_owner
    FOREIGN KEY (integration_id, seller_id) REFERENCES seller_integrations(id, seller_id);

CREATE TABLE conversation_messages (
    id BIGSERIAL PRIMARY KEY,
    seller_id UUID NOT NULL,
    conversation_id UUID NOT NULL,
    integration_id UUID NOT NULL,
    provider_message_id VARCHAR(512) NOT NULL,
    role VARCHAR(20) NOT NULL CHECK (role IN ('CUSTOMER', 'HUMAN')),
    content TEXT NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    client_side_correlation_id VARCHAR(100),
    CONSTRAINT uq_conversation_messages_provider_id UNIQUE (integration_id, provider_message_id),
    CONSTRAINT fk_conversation_messages_owner FOREIGN KEY (conversation_id, seller_id, integration_id)
        REFERENCES conversations(id, seller_id, integration_id) ON DELETE CASCADE
);
CREATE INDEX idx_conversation_messages_history ON conversation_messages(seller_id, conversation_id, id DESC);
