-- A conversational quote is not an Order. Keep its confirmation receipt and
-- stable command identity on the existing seller-scoped conversation so retries
-- and confirmations from different messages cannot create another order.
ALTER TABLE conversations ADD COLUMN checkout_context JSONB;
ALTER TABLE conversations ADD CONSTRAINT ck_conversations_checkout_context_object
    CHECK (checkout_context IS NULL OR jsonb_typeof(checkout_context) = 'object');
