-- Google is an additional identity credential on the existing seller account.
-- The existing personal_phone column is already nullable and remains unchanged.
ALTER TABLE sellers ADD COLUMN google_subject VARCHAR(255);
ALTER TABLE sellers ADD CONSTRAINT uk_sellers_google_subject UNIQUE (google_subject);
ALTER TABLE sellers ALTER COLUMN password DROP NOT NULL;
ALTER TABLE sellers ADD CONSTRAINT ck_sellers_auth_credential
    CHECK (password IS NOT NULL OR google_subject IS NOT NULL);
