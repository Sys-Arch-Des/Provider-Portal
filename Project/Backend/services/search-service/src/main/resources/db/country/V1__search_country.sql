-- Search DB of one country (ERD "2.5 Search"). Every country runs the same migrations; ${country} is its code.
-- A read model: the rooms belong to the Room Service, and nothing private about a provider is copied here (SEARCH-S02).

CREATE EXTENSION IF NOT EXISTS unaccent WITH SCHEMA public;
CREATE EXTENSION IF NOT EXISTS pg_trgm WITH SCHEMA public;

-- Text without case and accents: 'Đà Nẵng' becomes 'da nang'. Used for the stored text and for what the provider types.
-- unaccent() is only STABLE, because its dictionary could be replaced. We never replace it, so this is declared
-- IMMUTABLE, which generated columns need. NFC first: a Mac may send one letter as several characters.
-- Functions called here have their schema in the name: a restored backup runs without a search path.
CREATE FUNCTION search_plain(input text) RETURNS text
    LANGUAGE sql IMMUTABLE STRICT PARALLEL SAFE
    AS $$ SELECT lower(public.unaccent('public.unaccent'::regdictionary, normalize(input, NFC))) $$;

-- The plain text as single words. Punctuation goes, because PostgreSQL would keep 'hotel/spa' as one word. 'Wi-Fi' is
-- written both ways, so it always becomes 'wifi'.
CREATE FUNCTION search_words(input text) RETURNS text
    LANGUAGE sql IMMUTABLE STRICT PARALLEL SAFE
    AS $$ SELECT trim(regexp_replace(regexp_replace(public.search_plain(input), '[[:punct:][:space:][:cntrl:]]+', ' ', 'g'),
                                     '\mwi fi\M', 'wifi', 'g')) $$;

-- Codes as words: {FREE_WIFI,KITCHEN} becomes 'free wifi kitchen'.
CREATE FUNCTION search_code_words(codes text[]) RETURNS text
    LANGUAGE sql IMMUTABLE STRICT PARALLEL SAFE
    AS $$ SELECT lower(replace(array_to_string(codes, ' '), '_', ' ')) $$;

-- One row per active room. An archived room has no row.
CREATE TABLE search_listing (
    room_id             uuid          PRIMARY KEY,
    provider_id         uuid          NOT NULL,
    branch_id           uuid          NOT NULL,
    country_code        char(2)       NOT NULL CONSTRAINT search_listing_country CHECK (country_code = '${country}'),
    city_code           varchar(32)   NOT NULL,
    -- From the profile events, so empty until the first one arrives.
    provider_name       varchar(200),
    provider_category   varchar(16)   CHECK (provider_category IN ('RESORT', 'HOTEL', 'MOTEL_HOSTEL', 'HOMESTAY')),
    logo_url            varchar(500),
    room_name           varchar(200)  NOT NULL,
    room_type           varchar(32)   NOT NULL CHECK (room_type IN ('BUNK_BED', 'SINGLE_TWIN_BED', 'DOUBLE_BED')),
    -- No CHECK on the codes: the list is the Room Service's amenity table.
    amenities           text[]        NOT NULL DEFAULT '{}',
    price_amount        bigint        NOT NULL CHECK (price_amount > 0), -- per night, smallest unit
    currency            char(3)       NOT NULL,
    quantity            int           NOT NULL CHECK (quantity > 0),
    capacity            int           NOT NULL CHECK (capacity > 0),
    bookable            boolean       NOT NULL,
    -- The sale window, both days included. Null: open on that side, which nightly rows could not say.
    available_from      date,
    available_until     date,
    images              text[]        NOT NULL DEFAULT '{}', -- full-size URLs, the cover first
    description         text          NOT NULL,
    branch_address      varchar(500),
    source_version      bigint        NOT NULL CHECK (source_version >= 1), -- skip older room events
    updated_at          timestamptz   NOT NULL DEFAULT now(),
    CHECK (available_from IS NULL OR available_until IS NULL OR available_until >= available_from),
    -- PostgreSQL fills both, so no writer can forget them.
    provider_name_norm  text          GENERATED ALWAYS AS (search_plain(provider_name)) STORED,
    search_vector       tsvector      NOT NULL GENERATED ALWAYS AS (
        setweight(to_tsvector('simple'::regconfig, coalesce(search_words(provider_name), '')), 'A') ||
        setweight(to_tsvector('simple'::regconfig,
            search_words(room_name) || ' ' || search_code_words(ARRAY[room_type::text])), 'B') ||
        setweight(to_tsvector('simple'::regconfig,
            search_code_words(amenities) || ' ' || coalesce(search_code_words(ARRAY[provider_category::text]), '')), 'C') ||
        setweight(to_tsvector('simple'::regconfig, search_words(description)), 'D')
    ) STORED
);
CREATE INDEX search_listing_city_idx ON search_listing (city_code);
CREATE INDEX search_listing_provider_idx ON search_listing (provider_id);
CREATE INDEX search_listing_vector_idx ON search_listing USING gin (search_vector);
CREATE INDEX search_listing_amenities_idx ON search_listing USING gin (amenities);
CREATE INDEX search_listing_provider_name_idx ON search_listing USING gin (provider_name_norm gin_trgm_ops); -- part of a name

-- Free rooms per night, as Booking's inventory events report them. No row means that every room is free, if the listing
-- is bookable and the night is inside its sale window.
CREATE TABLE search_availability (
    room_id             uuid  NOT NULL REFERENCES search_listing (room_id) ON DELETE CASCADE,
    stay_date           date  NOT NULL,
    available_quantity  int   NOT NULL CHECK (available_quantity >= 0),
    PRIMARY KEY (room_id, stay_date)
);

-- The provider's overall rating, next to its rooms so a search never reads a second database (SEARCH-U01).
-- No foreign key: a rating may arrive before the provider's first room.
CREATE TABLE search_provider_rating (
    provider_id     uuid          PRIMARY KEY,
    overall_rating  numeric(2,1)  CHECK (overall_rating BETWEEN 0 AND 5), -- null: not rated yet
    rating_count    int           NOT NULL CHECK (rating_count >= 0),
    refreshed_at    timestamptz   NOT NULL
);
