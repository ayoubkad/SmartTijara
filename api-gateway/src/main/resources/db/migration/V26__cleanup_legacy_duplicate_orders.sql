-- ==============================================================================
-- Migration V26: Cleanup Legacy Duplicate Orders and Restore Inventory
--
-- REVERT SCRIPT (For emergency manual rollback):
-- 1. UPDATE orders SET status = 'CONFIRMED', cancel_reason = NULL, updated_at = NOW()
--    WHERE cancel_reason = 'LEGACY_DUPLICATE_SUPPRESSION';
-- 2. Restock rollback — items mapped by product_id:
--    UPDATE products p SET stock_quantity = p.stock_quantity - oi.quantity, updated_at = NOW()
--    FROM order_items oi JOIN orders o ON o.id = oi.order_id
--    WHERE o.cancel_reason = 'LEGACY_DUPLICATE_SUPPRESSION' AND p.id = oi.product_id;
-- 2b. Restock rollback — items mapped by name (product_id IS NULL):
--    UPDATE products p SET stock_quantity = p.stock_quantity - oi.quantity, updated_at = NOW()
--    FROM order_items oi JOIN orders o ON o.id = oi.order_id
--    WHERE o.cancel_reason = 'LEGACY_DUPLICATE_SUPPRESSION'
--      AND oi.product_id IS NULL
--      AND p.seller_id = o.seller_id
--      AND lower(regexp_replace(trim(p.name), '\s+', ' ', 'g'))
--        = lower(regexp_replace(trim(oi.product_name), '\s+', ' ', 'g'));
-- ==============================================================================

-- Step 1: Self-contained phone normalizer function with strict regex and 002120... fix
CREATE OR REPLACE FUNCTION normalize_moroccan_phone(raw_phone TEXT)
RETURNS TEXT LANGUAGE sql IMMUTABLE AS $$
    SELECT CASE
        WHEN raw_phone IS NULL OR btrim(raw_phone) = '' THEN raw_phone
        ELSE (
            WITH digits AS (
                SELECT regexp_replace(raw_phone, '[^0-9]', '', 'g') AS d
            )
            SELECT CASE
                WHEN d LIKE '00212%' THEN '212' || regexp_replace(substr(d, 6), '^0+', '')
                WHEN d ~ '^0[567]' AND length(d) = 10 THEN '212' || substr(d, 2)
                WHEN d ~ '^[567]' AND length(d) = 9 THEN '212' || d
                ELSE d
            END
            FROM digits
        )
    END;
$$;

-- Step 2: Add cancel_reason column
ALTER TABLE orders ADD COLUMN IF NOT EXISTS cancel_reason VARCHAR(100);

-- Step 3: Normalize historical customer phones
UPDATE orders
SET customer_phone = normalize_moroccan_phone(customer_phone),
    updated_at = NOW()
WHERE customer_phone IS NOT NULL
  AND customer_phone <> normalize_moroccan_phone(customer_phone);

-- Step 4: Staging duplicate candidates in temporary table
CREATE TEMP TABLE tmp_cancelled_duplicates AS
WITH duplicate_candidates AS (
    SELECT o.id AS dup_order_id,
           LAG(o.id) OVER w AS orig_order_id,
           o.created_at - LAG(o.created_at) OVER w AS time_diff
    FROM orders o
    JOIN order_items i ON i.order_id = o.id
    WHERE o.status = 'CONFIRMED'
    WINDOW w AS (
        PARTITION BY o.seller_id, 
                     COALESCE(o.conversation_id::text, o.customer_phone),
                     COALESCE(i.product_id::text, lower(regexp_replace(trim(i.product_name), '\s+', ' ', 'g'))),
                     i.quantity,
                     o.total_amount
        ORDER BY o.created_at ASC, o.order_number ASC
    )
)
SELECT DISTINCT d.dup_order_id AS order_id, o.seller_id
FROM duplicate_candidates d
JOIN orders o ON o.id = d.dup_order_id
WHERE d.orig_order_id IS NOT NULL
  AND d.orig_order_id <> d.dup_order_id
  AND d.time_diff <= INTERVAL '10 minutes';

-- Step 5: Cancel duplicate orders
UPDATE orders o
SET status = 'CANCELLED',
    cancel_reason = 'LEGACY_DUPLICATE_SUPPRESSION',
    updated_at = NOW()
FROM tmp_cancelled_duplicates c
WHERE o.id = c.order_id;

-- Step 6: Two-Pass Dynamic Restock
-- Pass 1: Restock items that have product_id
UPDATE products p
SET stock_quantity = p.stock_quantity + oi.quantity,
    updated_at = NOW()
FROM order_items oi
JOIN tmp_cancelled_duplicates c ON oi.order_id = c.order_id
WHERE p.id = oi.product_id
  AND oi.product_id IS NOT NULL;

-- Pass 2: Restock items where product_id IS NULL by normalized product_name
-- HARDENED: credits ONLY when exactly ONE product matches (ambiguous names -> safety check)
UPDATE products p
SET stock_quantity = p.stock_quantity + oi.quantity,
    updated_at = NOW()
FROM order_items oi
JOIN tmp_cancelled_duplicates c ON oi.order_id = c.order_id
WHERE oi.product_id IS NULL
  AND p.seller_id = c.seller_id
  AND lower(regexp_replace(trim(p.name), '\s+', ' ', 'g'))
    = lower(regexp_replace(trim(oi.product_name), '\s+', ' ', 'g'))
  AND (SELECT count(*) FROM products p2
       WHERE p2.seller_id = c.seller_id
         AND lower(regexp_replace(trim(p2.name), '\s+', ' ', 'g'))
           = lower(regexp_replace(trim(oi.product_name), '\s+', ' ', 'g'))) = 1;

-- Step 7: Safety Check DO block
DO $$
DECLARE unmapped int;
BEGIN
  SELECT count(*) INTO unmapped
  FROM order_items oi
  JOIN tmp_cancelled_duplicates c ON c.order_id = oi.order_id
  WHERE oi.product_id IS NULL
    AND (SELECT count(*) FROM products p
         WHERE p.seller_id = c.seller_id
           AND lower(regexp_replace(trim(p.name), '\s+', ' ', 'g'))
             = lower(regexp_replace(trim(oi.product_name), '\s+', ' ', 'g'))) <> 1;
  IF unmapped > 0 THEN
    RAISE WARNING 'V26: % cancelled duplicate item(s) could not be unambiguously restocked — manual reconciliation required', unmapped;
  END IF;
END $$;

DROP TABLE IF EXISTS tmp_cancelled_duplicates;
