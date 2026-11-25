-- Ordered product images (0..2, one cover) and one video of at most 25 seconds.
-- products(id, seller_id) is already unique (V20 uq_products_id_seller_id); the composite
-- foreign key below reuses that key. Cleanup is deferred so a row deleted and reinserted
-- in the same transaction is not destroyed.

ALTER TABLE products ALTER COLUMN cover_image_url TYPE VARCHAR(2000);

CREATE TABLE product_media (
    id UUID PRIMARY KEY,
    product_id UUID NOT NULL,
    seller_id UUID NOT NULL REFERENCES sellers(id),
    media_type VARCHAR(10) NOT NULL CHECK (media_type IN ('image', 'video')),
    resource_type VARCHAR(10) NOT NULL CHECK (resource_type IN ('image', 'video')),
    public_id VARCHAR(512),
    url VARCHAR(2000) NOT NULL,
    delivery_url VARCHAR(2000) NOT NULL,
    thumbnail_url VARCHAR(2000),
    mime_type VARCHAR(100),
    format VARCHAR(32),
    bytes BIGINT CHECK (bytes > 0),
    duration_seconds DOUBLE PRECISION,
    width INTEGER,
    height INTEGER,
    position INTEGER NOT NULL CHECK (position >= 0),
    is_cover BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    FOREIGN KEY (product_id, seller_id) REFERENCES products(id, seller_id) ON DELETE CASCADE,
    UNIQUE (product_id, media_type, position),
    CHECK (
        (media_type = 'image' AND resource_type = 'image' AND position BETWEEN 0 AND 2)
        OR (media_type = 'video' AND resource_type = 'video' AND position = 0 AND is_cover = FALSE
            AND duration_seconds IS NOT NULL AND duration_seconds > 0 AND duration_seconds <= 25.0)
    )
);

CREATE UNIQUE INDEX uq_product_media_cover ON product_media(product_id) WHERE media_type = 'image' AND is_cover = TRUE;
CREATE UNIQUE INDEX uq_product_media_video ON product_media(product_id) WHERE media_type = 'video';
CREATE INDEX idx_product_media_seller_product ON product_media(seller_id, product_id);
CREATE INDEX idx_product_media_public_id ON product_media(public_id) WHERE public_id IS NOT NULL;

CREATE TABLE product_media_staging (
    public_id VARCHAR(512) PRIMARY KEY,
    seller_id UUID NOT NULL REFERENCES sellers(id),
    resource_type VARCHAR(10) NOT NULL CHECK (resource_type IN ('image', 'video')),
    expires_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_product_media_staging_expiry ON product_media_staging(expires_at);

CREATE TABLE product_media_deletions (
    public_id VARCHAR(512) NOT NULL,
    resource_type VARCHAR(10) NOT NULL CHECK (resource_type IN ('image', 'video')),
    seller_id UUID NOT NULL,
    available_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    lease_owner UUID,
    lease_until TIMESTAMPTZ,
    attempt_count INTEGER NOT NULL DEFAULT 0 CHECK (attempt_count >= 0),
    last_error VARCHAR(255),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (public_id, resource_type)
);
CREATE INDEX idx_product_media_deletions_available ON product_media_deletions(available_at);

CREATE FUNCTION enqueue_product_media_deletion() RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.public_id IS NOT NULL AND NOT EXISTS (
        SELECT 1 FROM product_media WHERE public_id = OLD.public_id
    ) THEN
        INSERT INTO product_media_deletions(public_id, resource_type, seller_id)
        VALUES (OLD.public_id, OLD.resource_type, OLD.seller_id)
        ON CONFLICT (public_id, resource_type) DO NOTHING;
    END IF;
    RETURN NULL;
END;
$$;

CREATE CONSTRAINT TRIGGER trg_product_media_deletion
    AFTER DELETE ON product_media
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW
    EXECUTE FUNCTION enqueue_product_media_deletion();

INSERT INTO product_media (
    id, product_id, seller_id, media_type, resource_type, public_id, url, delivery_url, position, is_cover
)
SELECT gen_random_uuid(),
       p.id,
       p.seller_id,
       'image',
       'image',
       CASE
           WHEN p.cover_image_url ~* ('https://res\.cloudinary\.com/.+/smarttijara/products/' || p.seller_id::text || '/[A-Za-z0-9_-]+')
               THEN substring(p.cover_image_url FROM ('smarttijara/products/' || p.seller_id::text || '/[A-Za-z0-9_-]+'))
           ELSE NULL
       END,
       p.cover_image_url,
       p.cover_image_url,
       0,
       TRUE
FROM products p
WHERE p.cover_image_url IS NOT NULL AND btrim(p.cover_image_url) <> '';

ALTER TABLE conversation_message_attachments
    ADD COLUMN thumbnail_url VARCHAR(2000),
    ADD COLUMN duration_seconds DOUBLE PRECISION;
