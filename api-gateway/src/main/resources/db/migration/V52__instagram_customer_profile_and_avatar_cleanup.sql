-- Instagram customer profile enrichment and avatar cleanup
ALTER TABLE conversations ADD COLUMN IF NOT EXISTS instagram_username VARCHAR(100);
ALTER TABLE conversations ADD COLUMN IF NOT EXISTS customer_avatar_url TEXT;
ALTER TABLE conversations ADD COLUMN IF NOT EXISTS customer_avatar_public_id VARCHAR(255);
ALTER TABLE conversations ADD COLUMN IF NOT EXISTS profile_updated_at TIMESTAMPTZ;

-- Ensure fast cleanup of Instagram avatars when disconnecting an integration
CREATE INDEX IF NOT EXISTS idx_conversations_instagram_avatar_cleanup
    ON conversations (seller_id, customer_avatar_public_id)
    WHERE channel = 'INSTAGRAM' AND customer_avatar_public_id IS NOT NULL;
