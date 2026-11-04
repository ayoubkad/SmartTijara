-- Reuse the existing source-unique outbound reservation. V36's mandatory
-- Instagram integration could not represent a WhatsApp conversation.
ALTER TABLE conversations ADD CONSTRAINT uq_conversations_channel_owner UNIQUE (id, seller_id, channel);
ALTER TABLE conversation_messages ADD COLUMN channel VARCHAR(20) NOT NULL DEFAULT 'INSTAGRAM';
ALTER TABLE conversation_messages ALTER COLUMN integration_id DROP NOT NULL;
ALTER TABLE conversation_messages ADD COLUMN ai_epoch BIGINT;
ALTER TABLE conversation_messages ADD COLUMN delivery_failure_reason VARCHAR(32);
-- The existing integration FK still protects Instagram; this unconditional FK
-- protects tenant/channel ownership even when WhatsApp's integration is NULL.
ALTER TABLE conversation_messages ADD CONSTRAINT fk_conversation_messages_channel_owner
    FOREIGN KEY (conversation_id, seller_id, channel) REFERENCES conversations(id, seller_id, channel) ON DELETE CASCADE;
ALTER TABLE conversation_messages ADD CONSTRAINT ck_conversation_messages_channel_identity CHECK (
    (channel='INSTAGRAM' AND integration_id IS NOT NULL AND ai_epoch IS NULL AND delivery_failure_reason IS NULL)
    OR (channel='WHATSAPP' AND integration_id IS NULL AND role='AI'
        AND source_message_id IS NOT NULL AND length(btrim(source_message_id)) > 0
        AND ai_epoch IS NOT NULL AND ai_epoch >= 0 AND delivery_status IS NOT NULL)
);
ALTER TABLE conversation_messages ADD CONSTRAINT ck_conversation_messages_delivery_failure CHECK (
    delivery_failure_reason IS NULL OR (channel='WHATSAPP' AND (
        (delivery_status='FAILED' AND delivery_failure_reason IN ('NOT_ATTEMPTED','OUTCOME_UNKNOWN'))
        OR (delivery_status='SENT' AND delivery_failure_reason='ACCEPTED_HISTORY_FAILED')))
);
