-- Delivery status cannot distinguish generated answers from safe degraded replies.
-- Preserve historical rows as unknown; do not guess outcomes from private message text.
ALTER TABLE conversation_messages ADD COLUMN generation_outcome VARCHAR(20);
ALTER TABLE conversation_messages ADD COLUMN failure_category VARCHAR(40);
ALTER TABLE conversation_messages ADD CONSTRAINT ck_conversation_messages_generation_outcome CHECK (
    (generation_outcome IS NULL AND failure_category IS NULL)
    OR (role = 'AI' AND generation_outcome = 'SUCCESS' AND failure_category IS NULL)
    OR (role = 'AI' AND generation_outcome = 'DEGRADED' AND failure_category IS NOT NULL
        AND failure_category IN ('QUOTA_OR_RATE_LIMIT', 'TEMPORARY_PROVIDER_ERROR', 'TIMEOUT'))
);

-- Existing WhatsApp delivery retries must retain the same classification as their initial reply.
ALTER TABLE failed_agent_replies ADD COLUMN generation_outcome VARCHAR(20);
ALTER TABLE failed_agent_replies ADD COLUMN failure_category VARCHAR(40);
ALTER TABLE failed_agent_replies ADD CONSTRAINT ck_failed_agent_replies_generation_outcome CHECK (
    (generation_outcome IS NULL AND failure_category IS NULL)
    OR (generation_outcome = 'SUCCESS' AND failure_category IS NULL)
    OR (generation_outcome = 'DEGRADED' AND failure_category IS NOT NULL
        AND failure_category IN ('QUOTA_OR_RATE_LIMIT', 'TEMPORARY_PROVIDER_ERROR', 'TIMEOUT'))
);
