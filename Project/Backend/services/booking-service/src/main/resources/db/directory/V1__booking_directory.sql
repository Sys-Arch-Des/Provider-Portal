-- Booking Directory DB (not sharded, hot standby): finds the shard for a branch, room, quote,
-- booking or order, and claims each PP-08 / PP-04 before any shard write (PP contract v0.6 §4.2).

CREATE TABLE branch_shard_map (
    branch_id    uuid        PRIMARY KEY,
    shard_id     smallint    NOT NULL CHECK (shard_id >= 1),
    assigned_at  timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX branch_shard_map_shard_idx ON branch_shard_map (shard_id);

-- Filled from pp.room.events; PP-08 carries only roomId.
CREATE TABLE room_locator (
    room_id         uuid        PRIMARY KEY,
    branch_id       uuid        NOT NULL REFERENCES branch_shard_map (branch_id),
    source_version  bigint      NOT NULL,
    updated_at      timestamptz NOT NULL DEFAULT now()
);

-- QUOTE (PP-04 by quoteId) and BOOKING (approve, cancel, PP-05 by bookingId).
CREATE TABLE booking_locator (
    ref_type    varchar(16) NOT NULL CHECK (ref_type IN ('QUOTE', 'BOOKING')),
    ref_value   uuid        NOT NULL,
    branch_id   uuid        NOT NULL REFERENCES branch_shard_map (branch_id),
    shard_id    smallint    NOT NULL CHECK (shard_id >= 1),
    created_at  timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (ref_type, ref_value)
);

-- PP-06b: written by the relay from the shard's outbox after order_decision commits.
CREATE TABLE order_locator (
    platform_code  varchar(64)  NOT NULL,
    order_id       varchar(128) NOT NULL,
    branch_id      uuid         NOT NULL REFERENCES branch_shard_map (branch_id),
    shard_id       smallint     NOT NULL CHECK (shard_id >= 1),
    created_at     timestamptz  NOT NULL DEFAULT now(),
    PRIMARY KEY (platform_code, order_id)
);

-- Claims each PP-08 (quoteRequestId) and PP-04 (orderId) once, before any shard write.
CREATE TABLE command_dispatch (
    origin_platform_code  varchar(64)  NOT NULL,
    command_type          varchar(16)  NOT NULL CHECK (command_type IN ('PP-08', 'PP-04')),
    business_key          varchar(128) NOT NULL,
    verified_customer_id  varchar(128) NOT NULL,
    request_hash          char(64)     NOT NULL,
    branch_id             uuid,
    shard_id              smallint     CHECK (shard_id >= 1),
    state                 varchar(24)  NOT NULL CHECK (state IN ('BOUND', 'DIRECTORY_REJECTED')),
    rejection_code        varchar(32),
    created_at            timestamptz  NOT NULL DEFAULT now(),
    PRIMARY KEY (origin_platform_code, command_type, business_key),
    CHECK ((state = 'BOUND' AND branch_id IS NOT NULL AND shard_id IS NOT NULL AND rejection_code IS NULL)
        OR (state = 'DIRECTORY_REJECTED' AND rejection_code IS NOT NULL))
);

-- PP-06a: a customer's bookings across branches, paged by (check_in, booking_id).
CREATE TABLE customer_booking_index (
    platform_code  varchar(64)  NOT NULL,
    customer_id    varchar(128) NOT NULL,
    check_in       date         NOT NULL,
    booking_id     uuid         NOT NULL,
    branch_id      uuid         NOT NULL REFERENCES branch_shard_map (branch_id),
    shard_id       smallint     NOT NULL CHECK (shard_id >= 1),
    status         varchar(32)  NOT NULL CHECK (status IN
                       ('PENDING', 'APPROVED', 'CANCELLED_BY_CUSTOMER', 'CANCELLED_BY_PROVIDER', 'COMPLETED')),
    updated_at     timestamptz  NOT NULL DEFAULT now(),
    PRIMARY KEY (platform_code, customer_id, check_in, booking_id)
);
