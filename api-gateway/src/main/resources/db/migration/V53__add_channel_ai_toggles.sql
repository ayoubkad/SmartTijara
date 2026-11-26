-- Per-channel AI toggles on sellers (WhatsApp and Instagram)
ALTER TABLE sellers ADD COLUMN IF NOT EXISTS whatsapp_ai_enabled BOOLEAN NOT NULL DEFAULT TRUE;
ALTER TABLE sellers ADD COLUMN IF NOT EXISTS instagram_ai_enabled BOOLEAN NOT NULL DEFAULT TRUE;
