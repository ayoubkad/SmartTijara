ALTER TABLE sellers
  ADD COLUMN plan VARCHAR(20) NOT NULL DEFAULT 'FREE';

CREATE INDEX idx_sellers_plan ON sellers(plan);
