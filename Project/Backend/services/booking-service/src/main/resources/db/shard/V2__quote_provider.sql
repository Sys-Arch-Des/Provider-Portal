-- PP-08 retries must keep the original provider even when the room projection changes.
ALTER TABLE booking_quote ADD COLUMN provider_id uuid;

UPDATE booking_quote q
SET provider_id = r.provider_id
FROM room_snapshot r
WHERE r.room_id = q.room_id;

ALTER TABLE booking_quote ALTER COLUMN provider_id SET NOT NULL;
