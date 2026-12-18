BEGIN;

-- Note: gen_random_uuid() is built into PostgreSQL 13+.
-- On PostgreSQL < 13, enable: CREATE EXTENSION IF NOT EXISTS pgcrypto;

-- -----------------------------------------------------------------------------
-- Enums
-- 'SUCCEEDED' and 'ACTIVE' are explicitly referenced in the ERD entitlement note;
-- companion lifecycle values are standard defaults—adjust if your service differs.
-- -----------------------------------------------------------------------------
CREATE TYPE pms_pay_status AS ENUM (
    'PENDING',
    'SUCCEEDED',
    'FAILED',
    'CANCELLED',
    'REFUNDED'
);

CREATE TYPE sub_status AS ENUM (
    'PENDING',
    'ACTIVE',
    'EXPIRED',
    'CANCELLED'
);

CREATE TYPE publication_status AS ENUM (
    'PUBLISHED',
    'WITHDRAWN'
);

-- -----------------------------------------------------------------------------
-- Table: pms_payment
-- -----------------------------------------------------------------------------
CREATE TABLE pms_payment (
    payment_id        uuid           PRIMARY KEY DEFAULT gen_random_uuid(),
    provider_id       uuid           NOT NULL,
    -- Stored in minor units (e.g., 20000 = 200.00 USD) to match ERD bigint convention.
    amount            bigint         NOT NULL,
    currency          char(3)        NOT NULL DEFAULT 'USD',
    gateway_reference varchar        NOT NULL,
    status            pms_pay_status NOT NULL DEFAULT 'PENDING',
    failure_code      varchar(64),
    created_at        timestamptz    NOT NULL DEFAULT now(),
    paid_at           timestamptz,

    CONSTRAINT uq_pms_payment_gateway_ref UNIQUE (gateway_reference),
    -- Supports composite FK ensuring subscription references a payment for the same provider.
    CONSTRAINT uq_pms_payment_id_provider UNIQUE (payment_id, provider_id),
    CONSTRAINT chk_pms_payment_amount_positive CHECK (amount > 0),
    CONSTRAINT chk_pms_payment_currency_upper CHECK (currency = upper(currency)),
    CONSTRAINT chk_pms_payment_paid_at CHECK (status <> 'SUCCEEDED' OR paid_at IS NOT NULL)
);

CREATE INDEX idx_pms_payment_provider_status
    ON pms_payment (provider_id, status);

CREATE INDEX idx_pms_payment_created_at
    ON pms_payment (created_at);

-- -----------------------------------------------------------------------------
-- Table: pms_subscription
-- -----------------------------------------------------------------------------
CREATE TABLE pms_subscription (
    subscription_id uuid        PRIMARY KEY DEFAULT gen_random_uuid(),
    provider_id     uuid        NOT NULL,
    payment_id      uuid        NOT NULL,
    status          sub_status  NOT NULL DEFAULT 'PENDING',
    period_start    date        NOT NULL,
    period_end      date        NOT NULL,
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),

    CONSTRAINT uq_pms_subscription_payment UNIQUE (payment_id),
    -- Supports composite FK ensuring room publication belongs to the same provider.
    CONSTRAINT uq_pms_subscription_id_provider UNIQUE (subscription_id, provider_id),
    CONSTRAINT fk_pms_subscription_payment
        FOREIGN KEY (payment_id, provider_id)
        REFERENCES pms_payment (payment_id, provider_id)
        ON DELETE RESTRICT,
    CONSTRAINT chk_pms_subscription_period CHECK (period_end > period_start)
);

CREATE INDEX idx_pms_subscription_provider_status_period
    ON pms_subscription (provider_id, status, period_start, period_end);

-- -----------------------------------------------------------------------------
-- Table: pms_room_publication
-- -----------------------------------------------------------------------------
CREATE TABLE pms_room_publication (
    room_id           uuid               PRIMARY KEY,
    provider_id       uuid               NOT NULL,
    subscription_id   uuid               NOT NULL,
    allowed_platforms text[]             NOT NULL DEFAULT '{}',
    status            publication_status NOT NULL DEFAULT 'PUBLISHED',
    published_at      timestamptz        NOT NULL DEFAULT now(),
    withdrawn_at      timestamptz,

    CONSTRAINT fk_pms_room_publication_subscription
        FOREIGN KEY (subscription_id, provider_id)
        REFERENCES pms_subscription (subscription_id, provider_id)
        ON DELETE RESTRICT,
    CONSTRAINT chk_pms_room_pub_withdrawn_after_published
        CHECK (withdrawn_at IS NULL OR withdrawn_at >= published_at),
    CONSTRAINT chk_pms_room_pub_withdrawn_status
        CHECK (status <> 'WITHDRAWN' OR withdrawn_at IS NOT NULL)
);

CREATE INDEX idx_pms_room_publication_subscription
    ON pms_room_publication (subscription_id);

CREATE INDEX idx_pms_room_publication_provider_status
    ON pms_room_publication (provider_id, status);

CREATE INDEX idx_pms_room_publication_allowed_platforms
    ON pms_room_publication USING gin (allowed_platforms);

-- -----------------------------------------------------------------------------
-- View: currently entitled room publications (PP-PMS-S01 / S02)
-- -----------------------------------------------------------------------------
CREATE VIEW v_active_pms_room_publications AS
SELECT
    pub.room_id,
    pub.provider_id,
    pub.subscription_id,
    pub.allowed_platforms,
    pub.published_at,
    sub.period_start,
    sub.period_end
FROM pms_room_publication pub
JOIN pms_subscription sub
  ON sub.subscription_id = pub.subscription_id
 AND sub.provider_id     = pub.provider_id
WHERE pub.status = 'PUBLISHED'
  AND pub.withdrawn_at IS NULL
  AND sub.status = 'ACTIVE'
  AND CURRENT_DATE BETWEEN sub.period_start AND sub.period_end;

-- -----------------------------------------------------------------------------
-- Triggers
-- -----------------------------------------------------------------------------
CREATE OR REPLACE FUNCTION set_updated_at()
RETURNS trigger
LANGUAGE plpgsql
AS $$
BEGIN
    NEW.updated_at := now();
    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_pms_subscription_set_updated_at
    BEFORE UPDATE ON pms_subscription
    FOR EACH ROW
    EXECUTE FUNCTION set_updated_at();

-- Enforces ERD rule: activate only after pms_payment SUCCEEDED for same provider & 200 USD.
CREATE OR REPLACE FUNCTION enforce_pms_subscription_activation()
RETURNS trigger
LANGUAGE plpgsql
AS $$
DECLARE
    v_status      pms_pay_status;
    v_amount      bigint;
    v_currency    char(3);
    v_provider_id uuid;
BEGIN
    IF NEW.status = 'ACTIVE' THEN
        SELECT p.status, p.amount, p.currency, p.provider_id
          INTO v_status, v_amount, v_currency, v_provider_id
          FROM pms_payment p
         WHERE p.payment_id = NEW.payment_id;

        IF NOT FOUND THEN
            RAISE EXCEPTION 'Cannot activate subscription: payment % not found', NEW.payment_id;
        END IF;

        IF v_provider_id <> NEW.provider_id THEN
            RAISE EXCEPTION 'Cannot activate subscription: payment provider % does not match subscription provider %',
                v_provider_id, NEW.provider_id;
        END IF;

        IF v_status <> 'SUCCEEDED' THEN
            RAISE EXCEPTION 'Cannot activate subscription: payment % status is %, expected SUCCEEDED',
                NEW.payment_id, v_status;
        END IF;

        IF v_currency <> 'USD' OR v_amount <> 20000 THEN
            RAISE EXCEPTION 'Cannot activate subscription: payment % is % %, expected 20000 USD (200.00 USD)',
                NEW.payment_id, v_amount, v_currency;
        END IF;
    END IF;

    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_pms_subscription_activation
    BEFORE INSERT OR UPDATE OF status, payment_id, provider_id ON pms_subscription
    FOR EACH ROW
    EXECUTE FUNCTION enforce_pms_subscription_activation();

COMMIT;