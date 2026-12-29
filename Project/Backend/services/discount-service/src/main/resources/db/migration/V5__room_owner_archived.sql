-- #201: a room that the Room Service archives (room.upserted with a status other than ACTIVE) is marked here. Its
-- packages are removed when the event arrives, and it can't get a new one until a newer ACTIVE event restores it.
ALTER TABLE room_owner ADD COLUMN archived BOOLEAN NOT NULL DEFAULT false;
