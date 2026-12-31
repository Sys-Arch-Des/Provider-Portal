-- M2-64 review: every provider with a room, from room.upserted on pp.room.events. The Rating Service asks CP for
-- their statistics on a schedule, so Search gets a rating for every provider, not only for those who open their
-- Reviews page. No FK: providers live in the Account Service.

CREATE TABLE rated_provider (
    provider_id      UUID         PRIMARY KEY,
    next_refresh_at  TIMESTAMPTZ  NOT NULL,   -- a new provider is due at once
    first_seen_at    TIMESTAMPTZ  NOT NULL DEFAULT now()
);

-- Lets the refresh find the providers that are due.
CREATE INDEX ix_rated_provider_due ON rated_provider (next_refresh_at);
