-- V9: Add HNSW index for product embeddings concurrently.

-- Clean up the index if it exists but is INVALID (e.g., from a previous failed run).
-- Note: We can't use DROP INDEX CONCURRENTLY inside a DO block, but since an
-- INVALID index is not yet serving traffic and is essentially a broken metadata 
-- entry, a standard DROP is safe and fast here.
DO $$
BEGIN
    IF EXISTS (
        SELECT 1 FROM pg_class c 
        JOIN pg_index i ON c.oid = i.indexrelid 
        WHERE c.relname = 'idx_product_embeddings_hnsw' AND i.indisvalid = false
    ) THEN
        DROP INDEX idx_product_embeddings_hnsw;
    END IF;
END $$;

CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_product_embeddings_hnsw
    ON product_embeddings
    USING hnsw (embedding vector_cosine_ops)
    WITH (m = 16, ef_construction = 64);

-- Update statistics so the optimizer can immediately leverage the new index efficiently.
ANALYZE product_embeddings;
