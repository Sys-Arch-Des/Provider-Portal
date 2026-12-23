-- Owner of each room, copied from the Room Service's room.upserted events on pp.room.events (#106).
-- Assigning or removing a package and the PP-08 quote lookup check it, so a provider can only discount its own
-- rooms. source_version keeps the newest event: an older or repeated event changes nothing.
CREATE TABLE room_owner (
    room_id         UUID         PRIMARY KEY,
    provider_id     UUID         NOT NULL,
    source_version  BIGINT       NOT NULL,
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT now()
);
