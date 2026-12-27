-- Room Directory DB (not sharded): which country shard holds a branch or room, and who owns it.
-- An API path has only an ID, so this is read before any shard is touched.

CREATE TABLE branch_route (
    branch_id     uuid     PRIMARY KEY,
    provider_id   uuid     NOT NULL,
    country_code  char(2)  NOT NULL,
    archived      boolean  NOT NULL DEFAULT false
);
CREATE INDEX branch_route_provider_idx ON branch_route (provider_id);

CREATE TABLE room_route (
    room_id       uuid     PRIMARY KEY,
    branch_id     uuid     NOT NULL REFERENCES branch_route (branch_id),
    country_code  char(2)  NOT NULL,
    archived      boolean  NOT NULL DEFAULT false
);
CREATE INDEX room_route_branch_idx ON room_route (branch_id);
