-- V8: Add Full-Text Search (FTS) to products for Hybrid Search capabilities.
--
-- Rationale: Keyword matching is superior to vector search for specific product names,
-- SKU-like identifiers, and technical terms. Hybrid search (Vector + FTS) using
-- Reciprocal Rank Fusion (RRF) provides the best of both worlds.

-- 1. Add the tsvector column if it doesn't exist
DO $$ 
BEGIN 
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_name='products' AND column_name='fts') THEN
        ALTER TABLE products ADD COLUMN fts tsvector;
    END IF;
END $$;

-- 2. Create the GIN index for high-performance search
CREATE INDEX IF NOT EXISTS idx_products_fts ON products USING GIN(fts);

-- 3. Create the trigger function to automatically update the fts column
-- Weights: name (A - highest), category (B), description (C - lowest)
CREATE OR REPLACE FUNCTION update_product_fts() RETURNS trigger AS $$
BEGIN
    NEW.fts :=
        setweight(to_tsvector('simple', COALESCE(NEW.name, '')), 'A') ||
        setweight(to_tsvector('simple', COALESCE(NEW.category, '')), 'B') ||
        setweight(to_tsvector('simple', COALESCE(NEW.description, '')), 'C');
    RETURN NEW;
END
$$ LANGUAGE plpgsql;

-- 4. Attach the trigger (drop if exists to ensure idempotency)
DROP TRIGGER IF EXISTS trg_products_fts_update ON products;
CREATE TRIGGER trg_products_fts_update
    BEFORE INSERT OR UPDATE ON products
    FOR EACH ROW EXECUTE FUNCTION update_product_fts();

-- 5. Backfill existing data
-- Touching updated_at will fire the BEFORE UPDATE trigger and populate 'fts'
UPDATE products SET updated_at = NOW();
