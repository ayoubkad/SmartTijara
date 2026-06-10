-- V20: Enforce strict referential integrity for product embeddings.
-- Ensure product_embeddings(product_id, seller_id) references products(id, seller_id).

ALTER TABLE products ADD CONSTRAINT uq_products_id_seller_id UNIQUE (id, seller_id);

ALTER TABLE product_embeddings
    ADD CONSTRAINT fk_product_embeddings_products_tenant
    FOREIGN KEY (product_id, seller_id)
    REFERENCES products(id, seller_id)
    ON DELETE CASCADE;
