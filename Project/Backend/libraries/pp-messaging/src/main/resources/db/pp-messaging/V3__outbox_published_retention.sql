-- Expire acknowledged events oldest first without scanning pending deliveries.
CREATE INDEX outbox_event_published_age_idx ON outbox_event (published_at, seq)
    WHERE published_at IS NOT NULL;
