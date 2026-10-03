package com.smarttijara.product;

/** Same E5 passage hash as PgVectorStore; UUID and seller ownership are both required. */
final class ProductIndexConsistencySql {
    private ProductIndexConsistencySql() { }

    // String.trim() removes ASCII controls through space, not just SQL btrim's default space.
    private static final String TRIM_CHARACTERS =
            "(SELECT string_agg(chr(n), '') FROM generate_series(1, 32) n)";
    private static final String EXPECTED_CONTENT = "btrim(btrim(p.name, " + TRIM_CHARACTERS
            + ") || ' | ' || btrim(p.category, " + TRIM_CHARACTERS
            + ") || ' | ' || btrim(p.description, " + TRIM_CHARACTERS + "), " + TRIM_CHARACTERS + ")";
    static final String CURRENT_EMBEDDING = "e.product_id = p.id AND e.seller_id = p.seller_id "
            + "AND e.model_version = :embeddingModelVersion "
            + "AND e.content_hash = encode(sha256(convert_to('passage: ' || " + EXPECTED_CONTENT + ", 'UTF8')), 'hex')";
}
