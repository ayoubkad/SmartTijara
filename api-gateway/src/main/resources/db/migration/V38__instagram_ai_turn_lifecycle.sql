-- Extend the existing provider history; keep its tenant ownership and provider ID constraints.
ALTER TABLE conversation_messages DROP CONSTRAINT conversation_messages_role_check;
ALTER TABLE conversation_messages ADD CONSTRAINT ck_conversation_messages_role
    CHECK (role IN ('CUSTOMER', 'HUMAN', 'AI'));
ALTER TABLE conversation_messages ADD COLUMN delivery_status VARCHAR(20);
ALTER TABLE conversation_messages ADD COLUMN source_message_id VARCHAR(512);
ALTER TABLE conversation_messages ADD COLUMN ai_processing_status VARCHAR(20);
ALTER TABLE conversation_messages ADD COLUMN ai_request_id UUID;
ALTER TABLE conversation_messages ADD COLUMN ai_updated_at TIMESTAMPTZ;
ALTER TABLE conversation_messages ADD CONSTRAINT ck_conversation_messages_delivery_status
    CHECK (delivery_status IS NULL OR delivery_status IN ('SENDING', 'SENT', 'FAILED'));
ALTER TABLE conversation_messages ADD CONSTRAINT ck_conversation_messages_ai_processing_status
    CHECK (ai_processing_status IS NULL OR ai_processing_status IN
        ('QUEUED', 'DISPATCHED', 'GENERATING', 'COMPLETED', 'FAILED', 'SKIPPED'));
CREATE UNIQUE INDEX uq_conversation_messages_ai_source
    ON conversation_messages(conversation_id, source_message_id)
    WHERE role = 'AI' AND source_message_id IS NOT NULL;
CREATE INDEX idx_conversation_messages_ai_queued
    ON conversation_messages(id) WHERE ai_processing_status = 'QUEUED';
