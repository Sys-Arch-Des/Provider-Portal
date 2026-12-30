-- M2-67: the newest public profile of every provider, from pp.profile.events. Kept apart from the listings, because a
-- profile can arrive before the provider's first room and a room before the profile. Nothing private is copied here
-- (SEARCH-S02).
CREATE TABLE search_provider_profile (
    provider_id     uuid          PRIMARY KEY,
    name            varchar(255)  NOT NULL, -- as long as the Account Service allows
    category        varchar(16)   CHECK (category IN ('RESORT', 'HOTEL', 'MOTEL_HOSTEL', 'HOMESTAY')), -- null: not chosen yet
    logo_url        varchar(500),
    version         bigint        NOT NULL CHECK (version >= 1), -- skip older profile events
    updated_at      timestamptz   NOT NULL DEFAULT now()
);

-- The listing's copy of the name was limited to 200 characters. PostgreSQL cannot change the type of a column that a
-- generated column uses, so both generated columns and their indexes are made again, the same as in V1.
ALTER TABLE search_listing
    DROP COLUMN search_vector,
    DROP COLUMN provider_name_norm;
ALTER TABLE search_listing
    ALTER COLUMN provider_name TYPE varchar(255),
    -- The version of the profile this listing shows. 0: none yet, or a name that was typed in by hand.
    ADD COLUMN profile_version bigint NOT NULL DEFAULT 0;
ALTER TABLE search_listing
    ADD COLUMN provider_name_norm text GENERATED ALWAYS AS (search_plain(provider_name)) STORED,
    ADD COLUMN search_vector tsvector NOT NULL GENERATED ALWAYS AS (
        setweight(to_tsvector('simple'::regconfig, coalesce(search_words(provider_name), '')), 'A') ||
        setweight(to_tsvector('simple'::regconfig,
            search_words(room_name) || ' ' || search_code_words(ARRAY[room_type::text])), 'B') ||
        setweight(to_tsvector('simple'::regconfig,
            search_code_words(amenities) || ' ' || coalesce(search_code_words(ARRAY[provider_category::text]), '')), 'C') ||
        setweight(to_tsvector('simple'::regconfig, search_words(description)), 'D')
    ) STORED;
CREATE INDEX search_listing_vector_idx ON search_listing USING gin (search_vector);
CREATE INDEX search_listing_provider_name_idx ON search_listing USING gin (provider_name_norm gin_trgm_ops);
