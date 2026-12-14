-- Discount DB (2.8). Packages for Premium guests; one package per room (PP-DISCOUNT-S01).

CREATE TABLE discount_package (
    package_id        UUID          PRIMARY KEY,
    provider_id       TEXT          NOT NULL,
    name              VARCHAR(100)  NOT NULL,
    discount_percent  NUMERIC(5,2)  NOT NULL,
    status            TEXT          NOT NULL DEFAULT 'ACTIVE',
    created_at        TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at        TIMESTAMPTZ   NOT NULL DEFAULT now(),
    cancelled_at      TIMESTAMPTZ,
    CONSTRAINT ck_discount_package_name      CHECK (length(btrim(name)) > 0),
    CONSTRAINT ck_discount_package_percent   CHECK (discount_percent > 0 AND discount_percent <= 100),
    CONSTRAINT ck_discount_package_status    CHECK (status IN ('ACTIVE', 'CANCELLED')),
    -- Cancelling only changes the status, so old quotes can still find the package.
    CONSTRAINT ck_discount_package_cancelled CHECK ((status = 'CANCELLED') = (cancelled_at IS NOT NULL)),
    -- Target of the composite FK below.
    CONSTRAINT uq_discount_package_provider  UNIQUE (package_id, provider_id)
);

CREATE INDEX ix_discount_package_provider ON discount_package (provider_id, status);

CREATE TABLE room_policy (
    room_id      TEXT         PRIMARY KEY,   -- copied ID from the Room Service; PK = one package per room
    package_id   UUID         NOT NULL,
    provider_id  TEXT         NOT NULL,
    assigned_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    -- Composite FK (ERD review fix): a room can only use a package of the same provider.
    CONSTRAINT fk_room_policy_package FOREIGN KEY (package_id, provider_id)
        REFERENCES discount_package (package_id, provider_id) ON DELETE RESTRICT
);

CREATE INDEX ix_room_policy_package ON room_policy (package_id, provider_id);
