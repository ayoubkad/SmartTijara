-- One-shot migration to update model_version label from e5-base-v1 to multilingual-e5-base-v1
-- without requiring costly CPU re-embeddings for existing unchanged vectors.
UPDATE product_embeddings 
SET model_version = 'multilingual-e5-base-v1' 
WHERE model_version = 'e5-base-v1';
