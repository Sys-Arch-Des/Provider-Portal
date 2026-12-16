-- Booking shard schema (ERD "2.6 Reservations and payments", PP contract v0.6 §4, §7).
-- Every shard runs the same migration. All rows of one branch live on one shard (BE-M07),
-- so hold -> booking -> decision -> payment is one local transaction.
-- Enum-like columns use varchar + CHECK so values match the contract's wire names.

CREATE TABLE room_snapshot (
    room_id          uuid         PRIMARY KEY,
    provider_id      uuid         NOT NULL,
    branch_id        uuid         NOT NULL,
    name             varchar(200) NOT NULL,
    status           varchar(32)  NOT NULL,
    bookable         boolean      NOT NULL,
    available_from   date,
    available_until  date,
    quantity         int          NOT NULL CHECK (quantity >= 0),
    capacity         int          NOT NULL CHECK (capacity >= 1),
    price_amount     bigint       NOT NULL CHECK (price_amount >= 0),
    currency         char(3)      NOT NULL,
    timezone         varchar(64)  NOT NULL,
    source_version   bigint       NOT NULL,
    updated_at       timestamptz  NOT NULL DEFAULT now(),
    CHECK (available_until IS NULL OR available_from IS NULL OR available_until >= available_from)
);
CREATE INDEX room_snapshot_branch_idx ON room_snapshot (branch_id);

CREATE TABLE room_inventory_day (
    room_id            uuid NOT NULL REFERENCES room_snapshot (room_id) ON DELETE CASCADE,
    stay_date          date NOT NULL,
    branch_id          uuid NOT NULL,
    total_quantity     int  NOT NULL CHECK (total_quantity >= 0),
    held_quantity      int  NOT NULL DEFAULT 0 CHECK (held_quantity >= 0),
    reserved_quantity  int  NOT NULL DEFAULT 0 CHECK (reserved_quantity >= 0),
    PRIMARY KEY (room_id, stay_date),
    CONSTRAINT room_inventory_day_no_overbooking
        CHECK (held_quantity + reserved_quantity <= total_quantity)
);

CREATE TABLE booking_quote (
    quote_id             uuid         PRIMARY KEY,
    platform_code        varchar(64)  NOT NULL,
    quote_request_id     varchar(128) NOT NULL,
    request_hash         char(64)     NOT NULL,
    customer_id          varchar(128) NOT NULL,
    branch_id            uuid         NOT NULL,
    room_id              uuid         NOT NULL REFERENCES room_snapshot (room_id),
    check_in             date         NOT NULL,
    check_out            date         NOT NULL,
    quantity             int          NOT NULL CHECK (quantity >= 1),
    adults               int          NOT NULL CHECK (adults >= 1),
    children             int          NOT NULL CHECK (children >= 0),
    membership           varchar(16)  NOT NULL CHECK (membership IN ('STANDARD', 'PREMIUM')),
    discount_package_id  uuid,
    discount_percent     numeric(5, 2) CHECK (discount_percent BETWEEN 0 AND 100),
    subtotal_amount      bigint       NOT NULL CHECK (subtotal_amount >= 0),
    discount_amount      bigint       NOT NULL DEFAULT 0 CHECK (discount_amount >= 0),
    total_amount         bigint       NOT NULL CHECK (total_amount >= 0),
    currency             char(3)      NOT NULL,
    hold_status          varchar(16)  NOT NULL CHECK (hold_status IN ('HELD', 'CONVERTED', 'EXPIRED', 'RELEASED')),
    expires_at           timestamptz  NOT NULL,
    released_at          timestamptz,
    release_reason       varchar(32),
    used_by_order_id     varchar(128),
    created_at           timestamptz  NOT NULL DEFAULT now(),
    CHECK (check_out > check_in),
    CHECK (quantity <= adults + children),
    CONSTRAINT booking_quote_request_uq UNIQUE (platform_code, quote_request_id),
    CONSTRAINT booking_quote_order_uq UNIQUE (platform_code, used_by_order_id),
    CONSTRAINT booking_quote_room_uq UNIQUE (quote_id, room_id) -- target of the quote_hold_night room check
);
-- One active hold per customer and stay (contract §4.3).
CREATE UNIQUE INDEX booking_quote_one_active_hold_uq
    ON booking_quote (platform_code, customer_id, room_id, check_in, check_out)
    WHERE hold_status = 'HELD';
CREATE INDEX booking_quote_expiry_idx ON booking_quote (expires_at) WHERE hold_status = 'HELD';

CREATE TABLE quote_hold_night (
    quote_id   uuid NOT NULL,
    stay_date  date NOT NULL,
    room_id    uuid NOT NULL,
    quantity   int  NOT NULL CHECK (quantity >= 1),
    PRIMARY KEY (quote_id, stay_date),
    FOREIGN KEY (quote_id, room_id) REFERENCES booking_quote (quote_id, room_id), -- a night holds the quote's own room
    FOREIGN KEY (room_id, stay_date) REFERENCES room_inventory_day (room_id, stay_date)
);

CREATE TABLE booking (
    booking_id            uuid         PRIMARY KEY,
    platform_code         varchar(64)  NOT NULL,
    order_id              varchar(128) NOT NULL,
    quote_id              uuid         NOT NULL UNIQUE REFERENCES booking_quote (quote_id),
    provider_id           uuid         NOT NULL,
    branch_id             uuid         NOT NULL,
    room_id               uuid         NOT NULL,
    room_name             varchar(200) NOT NULL,
    customer_id           varchar(128) NOT NULL,
    customer_name         varchar(200),
    customer_email        varchar(320),
    membership            varchar(16)  NOT NULL CHECK (membership IN ('STANDARD', 'PREMIUM')),
    check_in              date         NOT NULL,
    check_out             date         NOT NULL,
    quantity              int          NOT NULL CHECK (quantity >= 1),
    adults                int          NOT NULL CHECK (adults >= 1),
    children              int          NOT NULL CHECK (children >= 0),
    total_amount          bigint       NOT NULL CHECK (total_amount >= 0),
    currency              char(3)      NOT NULL,
    discount_package_id   uuid,
    status                varchar(32)  NOT NULL CHECK (status IN
                              ('PENDING', 'APPROVED', 'CANCELLED_BY_CUSTOMER', 'CANCELLED_BY_PROVIDER', 'COMPLETED')),
    version               int          NOT NULL DEFAULT 1 CHECK (version >= 1),
    cancelled_by          varchar(16)  CHECK (cancelled_by IN ('CUSTOMER', 'RECEPTIONIST', 'SYSTEM')),
    cancellation_reason   text,
    review_eligible_from  timestamptz,
    property_timezone     varchar(64)  NOT NULL,
    provider_archived_at  timestamptz,
    created_at            timestamptz  NOT NULL DEFAULT now(),
    approved_at           timestamptz,
    cancelled_at          timestamptz,
    updated_at            timestamptz  NOT NULL DEFAULT now(),
    CHECK (check_out > check_in),
    CHECK (quantity <= adults + children),
    CONSTRAINT booking_order_uq UNIQUE (platform_code, order_id)
);
CREATE INDEX booking_branch_status_idx ON booking (branch_id, status, check_in);

-- The stored answer to one CP order (PP-04). REJECTED has no booking and no payment.
CREATE TABLE order_decision (
    platform_code       varchar(64)  NOT NULL,
    order_id            varchar(128) NOT NULL,
    customer_id         varchar(128) NOT NULL,
    requested_quote_id  varchar(128) NOT NULL,
    quote_id            uuid REFERENCES booking_quote (quote_id),
    branch_id           uuid         NOT NULL,
    request_hash        char(64)     NOT NULL,
    decision            varchar(16)  NOT NULL CHECK (decision IN ('ACCEPTED', 'REJECTED')),
    booking_id          uuid REFERENCES booking (booking_id),
    error_code          varchar(32)  CHECK (error_code IN
                            ('QUOTE_NOT_FOUND', 'QUOTE_EXPIRED', 'QUOTE_MISMATCH', 'QUOTE_ALREADY_USED',
                             'PAYMENT_MISMATCH', 'CAPTURE_ALREADY_USED', 'ROOM_NOT_FOUND')),
    decided_at          timestamptz  NOT NULL DEFAULT now(),
    PRIMARY KEY (platform_code, order_id),
    CHECK ((decision = 'ACCEPTED' AND booking_id IS NOT NULL AND error_code IS NULL)
        OR (decision = 'REJECTED' AND booking_id IS NULL AND error_code IS NOT NULL))
);

-- PP's mirror of CP's payment (PP decides, CP executes). Status is stored as CP sends it.
CREATE TABLE payment (
    payment_id               uuid         PRIMARY KEY,
    platform_code            varchar(64)  NOT NULL,
    order_id                 varchar(128) NOT NULL,
    booking_id               uuid         NOT NULL UNIQUE REFERENCES booking (booking_id),
    cp_payment_id            varchar(128) NOT NULL UNIQUE,
    payment_provider         varchar(16)  NOT NULL CHECK (payment_provider IN ('VNPAY', 'PAYPAL')),
    status                   varchar(40)  NOT NULL,
    base_amount              bigint       NOT NULL CHECK (base_amount >= 0),
    base_currency            char(3)      NOT NULL,
    gateway_amount           bigint       NOT NULL CHECK (gateway_amount >= 0),
    gateway_currency         char(3)      NOT NULL,
    capture_reference        varchar(128) NOT NULL UNIQUE,
    release_reference        varchar(128),
    refund_reference         varchar(128),
    return_payout_reference  varchar(128),
    payout_reference         varchar(128),
    paid_at                  timestamptz  NOT NULL,
    fx_rate                  numeric(20, 10),
    failure_code             varchar(64),
    updated_at               timestamptz  NOT NULL DEFAULT now(),
    CONSTRAINT payment_order_uq UNIQUE (platform_code, order_id),
    FOREIGN KEY (platform_code, order_id) REFERENCES order_decision (platform_code, order_id)
);

-- One PP-09 request; the idempotency key and payload hash stay the same on every resend.
CREATE TABLE payment_operation (
    operation_id                  uuid         PRIMARY KEY,
    payment_id                    uuid         NOT NULL REFERENCES payment (payment_id),
    idempotency_key               varchar(128) NOT NULL UNIQUE,
    type                          varchar(16)  NOT NULL CHECK (type IN
                                      ('VOID', 'REFUND', 'RETURN_PAYOUT', 'RELEASE', 'PAYOUT', 'QUERY')),
    status                        varchar(40)  NOT NULL CHECK (status IN
                                      ('PENDING', 'SUCCEEDED', 'FAILED', 'UNSUPPORTED', 'UNKNOWN_REQUIRES_RECONCILIATION')),
    version                       int          NOT NULL DEFAULT 1 CHECK (version >= 1),
    amount                        bigint       NOT NULL CHECK (amount >= 0),
    currency                      char(3)      NOT NULL,
    reason_code                   varchar(32)  NOT NULL CHECK (reason_code IN
                                      ('PROVIDER_APPROVED', 'CUSTOMER_CANCELLED', 'PROVIDER_CANCELLED')),
    payload_hash                  char(64)     NOT NULL,
    gateway_reference             varchar(128),
    failure_code                  varchar(64),
    attempts                      int          NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    created_at                    timestamptz  NOT NULL DEFAULT now(),
    updated_at                    timestamptz  NOT NULL DEFAULT now()
);
CREATE INDEX payment_operation_open_idx ON payment_operation (status)
    WHERE status IN ('PENDING', 'UNKNOWN_REQUIRES_RECONCILIATION');

-- One row per booking version (= reservationVersion on CP-01).
CREATE TABLE booking_status_history (
    booking_id   uuid        NOT NULL REFERENCES booking (booking_id),
    version      int         NOT NULL CHECK (version >= 1),
    change_kind  varchar(16) NOT NULL CHECK (change_kind IN ('STATUS', 'PAYMENT')),
    from_status  varchar(32),
    to_status    varchar(32) NOT NULL,
    actor        varchar(16) NOT NULL CHECK (actor IN ('CUSTOMER', 'RECEPTIONIST', 'SYSTEM')),
    at           timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (booking_id, version)
);

-- The stored answer to one PP-05 (customer cancellation).
CREATE TABLE cancellation_command (
    platform_code    varchar(64)  NOT NULL,
    cancellation_id  varchar(128) NOT NULL,
    booking_id       uuid         NOT NULL REFERENCES booking (booking_id),
    request_hash     char(64)     NOT NULL,
    result           jsonb        NOT NULL,
    decided_at       timestamptz  NOT NULL DEFAULT now(),
    PRIMARY KEY (platform_code, cancellation_id)
);

-- The transactional outbox (outbox_event) and inbox are created by pp-messaging (M2-10)
-- through its own Flyway location, not here.
