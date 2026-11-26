-- Retry intent must remain explicit; historical replies are ordinary AI replies.
ALTER TABLE failed_agent_replies
    ADD COLUMN escalation_notice BOOLEAN NOT NULL DEFAULT FALSE;
