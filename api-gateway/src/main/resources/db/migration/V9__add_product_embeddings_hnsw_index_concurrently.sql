-- V9: Add HNSW index for product embeddings concurrently.
-- 
-- Rationale: HNSW (Hierarchical Navigable Small World) provides fast 
-- approximate nearest neighbor search. Using CREATE INDEX CONCURRENTLY
-- prevents blocking concurrent writes to the product_embeddings table, 
-- ensuring zero-downtime deployment.
--
-- m=16, ef_construction=64 are balanced defaults for 10k - 1M rows.

CREATE INDEX CONCURRENTLY idx_product_embeddings_hnsw
    ON product_embeddings
    USING hnsw (embedding vector_cosine_ops)
    WITH (m = 16, ef_construction = 64);

-- Update statistics so the optimizer can immediately leverage the new index efficiently.
ANALYZE product_embeddings;
