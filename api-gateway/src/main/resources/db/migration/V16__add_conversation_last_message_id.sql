ALTER TABLE conversations
    ADD COLUMN IF NOT EXISTS last_message_id VARCHAR(64);

UPDATE conversations
SET last_message_id = md5(concat_ws('|',
    'conversation-message-backfill',
    id::text,
    COALESCE(last_message_role, ''),
    COALESCE(last_message, '')
))
WHERE last_message_id IS NULL
  AND last_message IS NOT NULL
  AND btrim(last_message) <> ''
  AND last_message_role IS NOT NULL
  AND btrim(last_message_role) <> '';
