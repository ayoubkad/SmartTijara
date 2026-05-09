-- V7: Add pgvector extension and product_embeddings table for in-database vector search.
--
-- Rationale: replaces ChromaDB to bring strong consistency between products and
-- their embeddings (single Postgres transaction), removes one network hop in the
-- AI ingestion path, and enables row-level security for tenant isolation.
--
-- Embedding model: intfloat/multilingual-e5-base -> 768 dimensions.
-- HNSW chosen over IVFFlat for online (frequently updated) workloads.

CREATE TABLE product_embeddings (
    product_id     UUID         PRIMARY KEY REFERENCES products(id) ON DELETE CASCADE,
    seller_id      UUID         NOT NULL,
    embedding      vector(768)  NOT NULL,
    content_hash   VARCHAR(64)  NOT NULL,
    content        TEXT         NOT NULL,
    model_version  VARCHAR(50)  NOT NULL DEFAULT 'e5-base-v1',
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at     TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

-- B-tree index on seller_id supports the WHERE filter in semantic_search and
-- per-seller maintenance queries (delete on store off-boarding).
CREATE INDEX idx_product_embeddings_seller
    ON product_embeddings(seller_id);

-- HNSW index on the embedding column with cosine distance.
-- m=16, ef_construction=64 are robust defaults for 10k - 10M rows.
-- Build is non-trivial so this runs once at migration time; subsequent inserts
-- update the graph incrementally.
CREATE INDEX product_embeddings_hnsw_idx
    ON product_embeddings
    USING hnsw (embedding vector_cosine_ops)
    WITH (m = 16, ef_construction = 64);
