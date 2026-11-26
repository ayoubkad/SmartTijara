-- Additive only: historical text replies keep NULL image metadata.
ALTER TABLE conversation_messages ADD COLUMN outbound_product_id UUID;
ALTER TABLE conversation_messages ADD COLUMN outbound_image_url VARCHAR(2000);
ALTER TABLE conversation_messages ADD CONSTRAINT ck_conversation_outbound_image
    CHECK ((outbound_product_id IS NULL AND outbound_image_url IS NULL)
        OR (role = 'AI' AND outbound_product_id IS NOT NULL AND outbound_image_url IS NOT NULL));
