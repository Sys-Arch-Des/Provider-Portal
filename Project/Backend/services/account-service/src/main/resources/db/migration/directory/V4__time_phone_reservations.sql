-- Profile phone edits (M2-28b) reserve the new number before the shard commits. The time lets the
-- recovery job finish or release a reservation that a crashed request left behind.
ALTER TABLE login_directory_entry
    ADD COLUMN reserved_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP;

CREATE INDEX ix_login_directory_open_change
    ON login_directory_entry (reserved_at) WHERE state = 'RESERVED' AND change_id IS NOT NULL;
