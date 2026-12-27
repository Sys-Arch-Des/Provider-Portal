-- Pair the pending sequence scan with a lookup for earlier unpublished events of the same key.
CREATE INDEX outbox_event_pending_key_idx ON outbox_event (aggregate_id, seq)
    WHERE published_at IS NULL;
