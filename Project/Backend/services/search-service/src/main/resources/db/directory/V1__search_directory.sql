-- Search Directory DB (not sharded): which country's search database holds a room.
-- PP-03 has only a room ID, so this is read before any country's database is touched.

CREATE TABLE room_route (
    room_id       uuid         PRIMARY KEY,
    country_code  char(2)      NOT NULL CHECK (country_code ~ '^[A-Z]{2}$'),
    updated_at    timestamptz  NOT NULL DEFAULT now()
);
