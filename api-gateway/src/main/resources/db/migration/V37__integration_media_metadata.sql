-- Provider metadata is not a sellable Product (no inferred prices/stock), and no binaries are copied.
CREATE TABLE integration_media (
    id BIGSERIAL PRIMARY KEY,
    integration_id UUID NOT NULL,
    seller_id UUID NOT NULL,
    external_media_id VARCHAR(80) NOT NULL,
    source VARCHAR(20) NOT NULL CHECK (source IN ('FEED','STORY')),
    metadata JSONB NOT NULL,
    imported_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE (integration_id, external_media_id),
    FOREIGN KEY (integration_id, seller_id) REFERENCES seller_integrations(id,seller_id) ON DELETE CASCADE
);
CREATE INDEX idx_integration_media_listing ON integration_media(seller_id,integration_id,id DESC);
