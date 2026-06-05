-- V18: Add WhatsApp onboarding tracking columns to sellers
ALTER TABLE sellers
    ADD COLUMN IF NOT EXISTS whatsapp_status VARCHAR(30),
    ADD COLUMN IF NOT EXISTS whatsapp_instance_name VARCHAR(255),
    ADD COLUMN IF NOT EXISTS whatsapp_setup_at TIMESTAMPTZ;
