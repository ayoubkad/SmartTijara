-- Retain the original conversation/ownership generation when a guarded WhatsApp reply enters the existing DLQ.
-- Historical replies keep their existing nullable metadata; no ownership is guessed or backfilled.
ALTER TABLE failed_agent_replies ADD COLUMN ai_conversation_id UUID;
ALTER TABLE failed_agent_replies ADD COLUMN ai_epoch BIGINT;
ALTER TABLE failed_agent_replies ADD CONSTRAINT ck_failed_agent_replies_ai_epoch
    CHECK ((ai_conversation_id IS NULL AND ai_epoch IS NULL)
        OR (ai_conversation_id IS NOT NULL AND ai_epoch IS NOT NULL AND ai_epoch >= 0));
