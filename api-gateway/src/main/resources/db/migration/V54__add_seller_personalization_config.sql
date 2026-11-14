-- Persist seller personalization studio configuration and maximum discount guardrail (0..20%)
ALTER TABLE sellers ADD COLUMN IF NOT EXISTS max_discount_percent INTEGER;
ALTER TABLE sellers ADD COLUMN IF NOT EXISTS studio_config_json TEXT;
