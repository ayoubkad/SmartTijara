-- V9: Add HNSW index for product embeddings when it is safe to do so.
--
-- Empty databases, including CI, can build the HNSW index directly during
-- Flyway because there is no data to lock or scan. Existing populated
-- environments skip the build here and leave zero-downtime creation to
-- scripts/db/ensure_vector_index.sh, which uses CREATE INDEX CONCURRENTLY.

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

DO $$
BEGIN
    IF EXISTS (
        SELECT 1
        FROM pg_class c
        JOIN pg_index i ON c.oid = i.indexrelid
        WHERE c.relname = 'idx_product_embeddings_hnsw'
          AND i.indisvalid = true
    ) THEN
        RAISE NOTICE 'HNSW index idx_product_embeddings_hnsw already exists and is valid.';
    ELSIF NOT EXISTS (SELECT 1 FROM product_embeddings LIMIT 1) THEN
        -- The table is empty, so a regular CREATE INDEX is instantaneous and
        -- does not threaten production availability. Populated tables are
        -- handled after deployment by ensure_vector_index.sh with
        -- CREATE INDEX CONCURRENTLY.
        CREATE INDEX IF NOT EXISTS idx_product_embeddings_hnsw
            ON product_embeddings
            USING hnsw (embedding vector_cosine_ops)
            WITH (m = 16, ef_construction = 64);

        ANALYZE product_embeddings;
        RAISE NOTICE 'Created HNSW index idx_product_embeddings_hnsw on empty product_embeddings table.';
    ELSE
        RAISE NOTICE 'product_embeddings is not empty; skipping HNSW index creation in Flyway. The post-deployment vector-index job must run ensure_vector_index.sh.';
    END IF;
END $$;
