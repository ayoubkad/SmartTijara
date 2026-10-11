-- Reserve with the confirmed order transaction; never backfill existing orders.
CREATE TABLE seller_order_notifications (
    order_id UUID PRIMARY KEY REFERENCES orders(id) ON DELETE CASCADE,
    seller_id UUID NOT NULL REFERENCES sellers(id) ON DELETE CASCADE,
    channel VARCHAR(20) NOT NULL DEFAULT 'WHATSAPP' CHECK (channel = 'WHATSAPP'),
    status VARCHAR(20) NOT NULL DEFAULT 'QUEUED'
        CHECK (status IN ('QUEUED', 'SENDING', 'SENT', 'SKIPPED', 'FAILED')),
    reason VARCHAR(64),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_seller_order_notifications_queued ON seller_order_notifications(created_at, order_id)
    WHERE status = 'QUEUED';
CREATE INDEX idx_seller_order_notifications_sending ON seller_order_notifications(updated_at)
    WHERE status = 'SENDING';
