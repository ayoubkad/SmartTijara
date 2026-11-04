-- Informational associations only. Historical rows remain unassociated; no backfill.
ALTER TABLE conversation_messages ADD COLUMN presented_product_ids UUID[];
ALTER TABLE conversation_messages ADD CONSTRAINT ck_conversation_presented_products
    CHECK (presented_product_ids IS NULL OR (
        role IS NOT DISTINCT FROM 'AI' AND array_ndims(presented_product_ids) = 1
        AND array_lower(presented_product_ids, 1) = 1
        AND cardinality(presented_product_ids) BETWEEN 1 AND 3
        AND array_position(presented_product_ids, NULL) IS NULL
    ));
