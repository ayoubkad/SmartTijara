-- V7: Add pgvector extension and product_embeddings table for in-database vector search.
--
-- Rationale: replaces ChromaDB to bring strong consistency between products and
-- their embeddings (single Postgres transaction), removes one network hop in the
-- AI ingestion path, and enables row-level security for tenant isolation.
--
-- Embedding model: intfloat/multilingual-e5-base -> 768 dimensions.
-- HNSW chosen over IVFFlat for online (frequently updated) workloads.
--
-- Model-evolution playbook (vector(768) keeps HNSW fast, but is dimension-locked):
--   1. Add a sibling column for the new model:
--        ALTER TABLE product_embeddings ADD COLUMN embedding_v2 vector(<new_dim>);
--   2. Backfill embedding_v2 in the application layer using the new encoder,
--      bumping `model_version` per row as you go.
--   3. Build the new index concurrently:
--        CREATE INDEX CONCURRENTLY product_embeddings_v2_hnsw_idx
--          ON product_embeddings USING hnsw (embedding_v2 vector_cosine_ops);
--   4. Switch reads to embedding_v2 (filter by `model_version`), then drop the
--      old column + index in a final migration.

-- Ensure the pgvector extension is available. This is idempotent and makes the
-- migration self-sufficient across environments (docker-compose preloads it via
-- postgres-init, but Testcontainers and fresh databases rely on this line).
-- Requires the pgvector/pgvector image (or equivalent) where the shared library
-- is present.
CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE IF NOT EXISTS product_embeddings (
    product_id     UUID         PRIMARY KEY REFERENCES products(id) ON DELETE CASCADE,
    seller_id      UUID         NOT NULL,
    embedding      vector(768)  NOT NULL,
    content_hash   VARCHAR(64)  NOT NULL,
    content        TEXT         NOT NULL,
    model_version  VARCHAR(50)  NOT NULL DEFAULT 'e5-base-v1',
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at     TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    -- Multi-tenant integrity: an upsert keyed on (seller_id, product_id) hits
    -- this constraint when seller matches, and a cross-tenant write attempt
    -- (same product_id, different seller_id) instead violates the product_id
    -- PRIMARY KEY -- preventing one seller's embeddings from being silently
    -- overwritten by another's via a buggy caller.
    CONSTRAINT uq_product_embeddings_tenant_product UNIQUE (seller_id, product_id)
);

-- B-tree index on seller_id supports the WHERE filter in semantic_search and
-- per-seller maintenance queries (delete on store off-boarding).
CREATE INDEX IF NOT EXISTS idx_product_embeddings_seller
    ON product_embeddings(seller_id);

-- Keep `updated_at` accurate for any UPDATE path (DEFAULT NOW() only fires on
-- INSERT). The application's ON CONFLICT clause sets it explicitly today, but
-- this trigger guarantees correctness for ad-hoc UPDATEs and future writers.
CREATE OR REPLACE FUNCTION set_product_embeddings_updated_at() RETURNS trigger AS $$
BEGIN
    NEW.updated_at := NOW();
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_product_embeddings_updated_at ON product_embeddings;
CREATE TRIGGER trg_product_embeddings_updated_at
    BEFORE UPDATE ON product_embeddings
    FOR EACH ROW EXECUTE FUNCTION set_product_embeddings_updated_at();

-- The HNSW index is created in V9 with CREATE INDEX CONCURRENTLY so it does
-- not block concurrent INSERT/UPDATE traffic during deploy. See
-- V9__add_product_embeddings_hnsw_index_concurrently.sql.
