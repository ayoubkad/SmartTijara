-- Normalize customer_phone (same rules as PhoneNormalizer.normalizeMoroccan),
-- remove historical duplicates, then enforce a named UNIQUE constraint on (seller_id, customer_phone).
--
-- seller_id is the tenant key in this schema (equivalent to tenant_id in multi-tenant designs).
-- Replaces the anonymous unique index uk_conversations_seller_phone (V12) with a named constraint
-- so application code can catch DataIntegrityViolationException and merge into the existing row.

CREATE OR REPLACE FUNCTION normalize_moroccan_phone(raw_phone TEXT)
RETURNS TEXT
LANGUAGE sql
IMMUTABLE
AS $$
    SELECT CASE
        WHEN raw_phone IS NULL OR btrim(raw_phone) = '' THEN raw_phone
        ELSE (
            WITH digits AS (
                SELECT regexp_replace(raw_phone, '[^0-9]', '', 'g') AS d
            )
            SELECT CASE
                WHEN d ~ '^0.' AND length(d) >= 9 THEN '212' || substr(d, 2)
                WHEN length(d) = 9 AND d ~ '^[67]' THEN '212' || d
                ELSE d
            END
            FROM digits
        )
    END;
$$;

-- 1) Remove duplicates using NORMALIZED phone *before* updating rows (avoids unique violations mid-migration).
--    Keeps the row with the latest last_activity (then updated_at, then id).
DELETE FROM conversations c
USING (
    SELECT id
    FROM (
        SELECT id,
               ROW_NUMBER() OVER (
                   PARTITION BY seller_id, normalize_moroccan_phone(customer_phone)
                   ORDER BY last_activity DESC, updated_at DESC, id
               ) AS rn
        FROM conversations
        WHERE customer_phone IS NOT NULL AND btrim(customer_phone) <> ''
    ) ranked
    WHERE rn > 1
) duplicates
WHERE c.id = duplicates.id;

-- 2) Normalize all remaining phones to the canonical form.
UPDATE conversations
SET customer_phone = normalize_moroccan_phone(customer_phone),
    updated_at = NOW()
WHERE customer_phone IS NOT NULL
  AND customer_phone <> normalize_moroccan_phone(customer_phone);

-- 3) Replace the V12 unique index with an explicit named constraint (same columns).
DROP INDEX IF EXISTS uk_conversations_seller_phone;

ALTER TABLE conversations
    ADD CONSTRAINT uq_conversations_seller_customer_phone
    UNIQUE (seller_id, customer_phone);

COMMENT ON CONSTRAINT uq_conversations_seller_customer_phone ON conversations IS
    'One conversation per seller (tenant) and normalized customer_phone; prevents duplicate rows from webhooks or manual API calls.';
