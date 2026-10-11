-- Preserve normalized Instagram source facts after the inbox content is cleared.
-- Historical rows remain unknown; no payloads, URLs or guessed phone numbers are stored.
ALTER TABLE provider_webhook_inbox ADD COLUMN source_kind VARCHAR(32);
ALTER TABLE provider_webhook_inbox ADD COLUMN source_subtype VARCHAR(40);
ALTER TABLE provider_webhook_inbox ADD COLUMN attachment_count INTEGER;
ALTER TABLE conversation_messages ADD COLUMN source_kind VARCHAR(32);
ALTER TABLE conversation_messages ADD COLUMN source_subtype VARCHAR(40);
ALTER TABLE conversation_messages ADD COLUMN attachment_count INTEGER;

ALTER TABLE provider_webhook_inbox ADD CONSTRAINT ck_provider_inbox_source_metadata CHECK (
    (source_kind IS NULL AND source_subtype IS NULL AND attachment_count IS NULL)
    OR (source_kind IS NOT NULL AND source_subtype IS NOT NULL
        AND source_kind IN ('SUPPORTED_TEXT','SUPPORTED_MEDIA','AUXILIARY_EVENT','UNSUPPORTED_MEDIA','IGNORED_EVENT','UNKNOWN_EVENT')
        AND source_subtype IN ('TEXT','QUICK_REPLY','IMAGE','AUDIO','VIDEO','FILE','MEDIA','SHARE','IG_POST','STORY_MENTION',
            'IG_REEL','REEL','STORY','IG_STORY','MIXED','UNKNOWN','LEGACY_UNKNOWN','META_UNSUPPORTED','STORY_REPLY',
            'REFERRAL','REACTION','READ','POSTBACK','MESSAGE_EDIT','ECHO','DELETED','SELF','EMPTY')
        AND (attachment_count IS NULL OR attachment_count >= 0))
);
ALTER TABLE conversation_messages ADD CONSTRAINT ck_conversation_messages_source_metadata CHECK (
    (source_kind IS NULL AND source_subtype IS NULL AND attachment_count IS NULL)
    OR (source_kind IS NOT NULL AND source_subtype IS NOT NULL AND role='CUSTOMER'
        AND source_kind IN ('SUPPORTED_TEXT','SUPPORTED_MEDIA','AUXILIARY_EVENT','UNSUPPORTED_MEDIA','IGNORED_EVENT','UNKNOWN_EVENT')
        AND source_subtype IN ('TEXT','QUICK_REPLY','IMAGE','AUDIO','VIDEO','FILE','MEDIA','SHARE','IG_POST','STORY_MENTION',
            'IG_REEL','REEL','STORY','IG_STORY','MIXED','UNKNOWN','LEGACY_UNKNOWN','META_UNSUPPORTED','STORY_REPLY',
            'REFERRAL','REACTION','READ','POSTBACK','MESSAGE_EDIT','ECHO','DELETED','SELF','EMPTY')
        AND (attachment_count IS NULL OR attachment_count >= 0))
);
