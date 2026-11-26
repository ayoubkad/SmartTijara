-- V42 is already applied: keep its checksum immutable and tighten only its nullable CHECK branches.
-- PostgreSQL accepts an UNKNOWN CHECK result; explicit non-null outcome guards reject partial metadata.
ALTER TABLE conversation_messages DROP CONSTRAINT ck_conversation_messages_generation_outcome;
ALTER TABLE conversation_messages ADD CONSTRAINT ck_conversation_messages_generation_outcome CHECK (
    (generation_outcome IS NULL AND failure_category IS NULL)
    OR (generation_outcome IS NOT NULL AND role = 'AI' AND generation_outcome = 'SUCCESS' AND failure_category IS NULL)
    OR (generation_outcome IS NOT NULL AND role = 'AI' AND generation_outcome = 'DEGRADED' AND failure_category IS NOT NULL
        AND failure_category IN ('QUOTA_OR_RATE_LIMIT', 'TEMPORARY_PROVIDER_ERROR', 'TIMEOUT'))
);

ALTER TABLE failed_agent_replies DROP CONSTRAINT ck_failed_agent_replies_generation_outcome;
ALTER TABLE failed_agent_replies ADD CONSTRAINT ck_failed_agent_replies_generation_outcome CHECK (
    (generation_outcome IS NULL AND failure_category IS NULL)
    OR (generation_outcome IS NOT NULL AND generation_outcome = 'SUCCESS' AND failure_category IS NULL)
    OR (generation_outcome IS NOT NULL AND generation_outcome = 'DEGRADED' AND failure_category IS NOT NULL
        AND failure_category IN ('QUOTA_OR_RATE_LIMIT', 'TEMPORARY_PROVIDER_ERROR', 'TIMEOUT'))
);
