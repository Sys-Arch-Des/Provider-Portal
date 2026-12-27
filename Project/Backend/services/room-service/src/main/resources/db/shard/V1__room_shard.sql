-- Room shard schema (ERD "2.4 Room resources"). Every shard runs the same migrations and holds one country's branches;
-- ${shard_country} is that country. Enum-like columns use varchar + CHECK with the contract's wire names.

-- The agreed cities of the squad's sub-region, for both countries. A branch can only be in one of these.
CREATE TABLE service_city (
    city_code     varchar(32)  PRIMARY KEY,
    country_code  char(2)      NOT NULL,
    name          varchar(100) NOT NULL,
    timezone      varchar(64)  NOT NULL,
    currency      char(3)      NOT NULL,
    CONSTRAINT service_city_country_uq UNIQUE (city_code, country_code) -- target of the branch FK
);

-- Copy of the provider's public profile. Version 0 is a placeholder written with the provider's first branch;
-- the first profile event replaces it.
CREATE TABLE provider_snapshot (
    provider_id      uuid         PRIMARY KEY,
    display_name     varchar(200),
    category         varchar(16)  CHECK (category IN ('RESORT', 'HOTEL', 'MOTEL_HOSTEL', 'HOMESTAY')),
    logo_url         varchar(500),
    profile_version  bigint       NOT NULL DEFAULT 0 CHECK (profile_version >= 0),
    updated_at       timestamptz  NOT NULL DEFAULT now(),
    CHECK (profile_version = 0 OR (display_name IS NOT NULL AND category IS NOT NULL))
);

CREATE TABLE branch (
    branch_id     uuid         PRIMARY KEY,
    provider_id   uuid         NOT NULL REFERENCES provider_snapshot (provider_id),
    name          varchar(200) NOT NULL,
    address_line  varchar(300) NOT NULL,
    city_code     varchar(32)  NOT NULL,
    country_code  char(2)      NOT NULL,
    postcode      varchar(16)  NOT NULL,
    phone         varchar(32)  NOT NULL,
    version       bigint       NOT NULL CHECK (version >= 1),
    created_at    timestamptz  NOT NULL,
    updated_at    timestamptz  NOT NULL,
    -- The sub-region rule (PP-ROOM-S01): a listed city, with that city's country.
    CONSTRAINT branch_city_fk FOREIGN KEY (city_code, country_code) REFERENCES service_city (city_code, country_code),
    CONSTRAINT branch_shard_country CHECK (country_code = '${shard_country}'),
    CONSTRAINT branch_owner_uq UNIQUE (branch_id, provider_id) -- target of the room FK
);
CREATE INDEX branch_provider_idx ON branch (provider_id);

CREATE TABLE room (
    room_id                uuid         PRIMARY KEY,
    branch_id              uuid         NOT NULL,
    provider_id            uuid         NOT NULL,
    name                   varchar(200) NOT NULL,
    description            text         NOT NULL,
    room_type              varchar(32)  NOT NULL CHECK (room_type IN ('BUNK_BED', 'SINGLE_TWIN_BED', 'DOUBLE_BED')),
    max_guests             int          NOT NULL CHECK (max_guests > 0),
    quantity               int          NOT NULL CHECK (quantity > 0),
    price_per_night_minor  bigint       NOT NULL CHECK (price_per_night_minor > 0),
    currency               char(3)      NOT NULL,
    available_from         date,
    available_until        date,
    bookable               boolean      NOT NULL,
    version                bigint       NOT NULL CHECK (version >= 1),
    created_at             timestamptz  NOT NULL,
    updated_at             timestamptz  NOT NULL,
    CHECK (available_from IS NULL OR available_until IS NULL OR available_until >= available_from),
    -- A room always has the same owner as its branch.
    CONSTRAINT room_branch_fk FOREIGN KEY (branch_id, provider_id) REFERENCES branch (branch_id, provider_id)
);
CREATE INDEX room_branch_idx ON room (branch_id);

CREATE TABLE room_image (
    image_id    uuid         PRIMARY KEY,
    room_id     uuid         NOT NULL REFERENCES room (room_id),
    object_key  varchar(300) NOT NULL,
    public_url  varchar(500) NOT NULL,
    thumb_url   varchar(500) NOT NULL,
    sort_order  int          NOT NULL CHECK (sort_order >= 0), -- 0 is the cover
    width_px    int          NOT NULL CHECK (width_px > 0),
    height_px   int          NOT NULL CHECK (height_px > 0),
    size_bytes  int          NOT NULL CHECK (size_bytes > 0),
    alt_text    varchar(300),
    created_at  timestamptz  NOT NULL DEFAULT now()
);
CREATE INDEX room_image_room_idx ON room_image (room_id, sort_order);

CREATE TABLE amenity (
    code    varchar(32)  PRIMARY KEY,
    label   varchar(100) NOT NULL,
    source  varchar(16)  NOT NULL CHECK (source IN ('ROOM_SRS', 'SEARCH_SRS')),
    active  boolean      NOT NULL DEFAULT true
);

CREATE TABLE room_amenity (
    room_id       uuid        NOT NULL REFERENCES room (room_id),
    amenity_code  varchar(32) NOT NULL REFERENCES amenity (code),
    assigned_at   timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (room_id, amenity_code)
);

-- Archiving (PP-ROOM-S04) moves a row here under the same ID and deletes the live row in the same transaction.
CREATE TABLE branch_archive (
    branch_id    uuid         PRIMARY KEY,
    provider_id  uuid         NOT NULL,
    snapshot     jsonb        NOT NULL,
    archived_at  timestamptz  NOT NULL,
    archived_by  uuid         NOT NULL,
    reason       varchar(300) NOT NULL
);
CREATE INDEX branch_archive_provider_idx ON branch_archive (provider_id);

CREATE TABLE room_archive (
    room_id                uuid         PRIMARY KEY,
    branch_id              uuid         NOT NULL,
    provider_id            uuid         NOT NULL,
    name                   varchar(200) NOT NULL,
    room_type              varchar(32)  NOT NULL CHECK (room_type IN ('BUNK_BED', 'SINGLE_TWIN_BED', 'DOUBLE_BED')),
    price_per_night_minor  bigint       NOT NULL,
    currency               char(3)      NOT NULL,
    images                 jsonb        NOT NULL,
    amenities              jsonb        NOT NULL,
    snapshot               jsonb        NOT NULL,
    archived_at            timestamptz  NOT NULL,
    archived_by            uuid         NOT NULL,
    reason                 varchar(300) NOT NULL
);
CREATE INDEX room_archive_provider_idx ON room_archive (provider_id);
