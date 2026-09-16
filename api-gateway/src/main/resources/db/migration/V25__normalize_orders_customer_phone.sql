-- Migration V25: Normalize existing customer phone numbers in orders table to standard Moroccan format (212XXXXXXXXX)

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
                WHEN d LIKE '00212%' THEN substr(d, 3)
                WHEN d ~ '^0.' AND length(d) >= 9 THEN '212' || substr(d, 2)
                WHEN length(d) = 9 AND d ~ '^[567]' THEN '212' || d
                ELSE d
            END
            FROM digits
        )
    END;
$$;

UPDATE orders
SET customer_phone = normalize_moroccan_phone(customer_phone),
    updated_at = NOW()
WHERE customer_phone IS NOT NULL
  AND customer_phone <> normalize_moroccan_phone(customer_phone);
