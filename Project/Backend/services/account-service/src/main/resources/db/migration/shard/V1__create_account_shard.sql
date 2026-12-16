CREATE TABLE provider_account (
    account_id uuid PRIMARY KEY,
    role text NOT NULL DEFAULT 'RECEPTIONIST',
    company_name text NOT NULL,
    address text NOT NULL,
    country_of_residence text NOT NULL,
    email text NOT NULL,
    phone text NOT NULL,
    auth_method text NOT NULL,
    password_hash text,
    account_status text NOT NULL,
    blocked_until timestamptz,
    version bigint NOT NULL DEFAULT 1,
    CONSTRAINT ck_provider_account_role CHECK (role = 'RECEPTIONIST'),
    CONSTRAINT ck_provider_account_details CHECK (
        country_of_residence ~ '^[A-Z]{2}$'
        AND btrim(company_name) <> '' AND btrim(address) <> '' AND btrim(email) <> '' AND btrim(phone) <> ''
    ),
    CONSTRAINT ck_provider_account_status CHECK (account_status IN ('PENDING_ACTIVATION', 'ACTIVE')),
    CONSTRAINT ck_provider_account_credentials CHECK (
        (auth_method = 'LOCAL' AND password_hash IS NOT NULL AND btrim(password_hash) <> '')
        OR (auth_method = 'SSO' AND password_hash IS NULL AND account_status = 'ACTIVE')
    ),
    CONSTRAINT ck_provider_account_version CHECK (version > 0)
);

CREATE TABLE activation_challenge (
    account_id uuid NOT NULL REFERENCES provider_account (account_id),
    version integer NOT NULL,
    token_hash text,
    expires_at timestamptz NOT NULL,
    state text NOT NULL,
    encrypted_message bytea,
    next_resend_at timestamptz,
    PRIMARY KEY (account_id, version),
    CONSTRAINT ck_activation_challenge_version CHECK (version > 0),
    CONSTRAINT ck_activation_challenge_state CHECK (state IN ('CURRENT', 'USED', 'EXPIRED', 'REPLACED')),
    CONSTRAINT ck_activation_challenge_token CHECK (
        state <> 'CURRENT' OR (token_hash IS NOT NULL AND btrim(token_hash) <> '')
    )
);

CREATE UNIQUE INDEX uq_activation_challenge_current
    ON activation_challenge (account_id) WHERE state = 'CURRENT';

CREATE TABLE activation_send (
    send_id uuid PRIMARY KEY,
    account_id uuid NOT NULL,
    version integer NOT NULL,
    state text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    provider_message_id text,
    accepted_at timestamptz,
    attempt_count integer NOT NULL DEFAULT 0,
    UNIQUE (account_id, send_id),
    FOREIGN KEY (account_id, version) REFERENCES activation_challenge (account_id, version),
    CONSTRAINT ck_activation_send_state CHECK (state IN ('QUEUED', 'ACCEPTED', 'UNCERTAIN', 'RETIRED')),
    CONSTRAINT ck_activation_send_attempts CHECK (attempt_count >= 0)
);

CREATE INDEX ix_activation_send_challenge ON activation_send (account_id, version);

CREATE TABLE resend_request (
    account_id uuid NOT NULL,
    request_id uuid NOT NULL,
    send_id uuid NOT NULL,
    PRIMARY KEY (account_id, request_id),
    FOREIGN KEY (account_id, send_id) REFERENCES activation_send (account_id, send_id)
);

CREATE TABLE app_session (
    session_id uuid PRIMARY KEY,
    account_id uuid NOT NULL REFERENCES provider_account (account_id),
    auth_method text NOT NULL,
    issued_at timestamptz NOT NULL,
    refresh_secret_hash text,
    refresh_expires_at timestamptz NOT NULL,
    revoked_at timestamptz,
    latest_access_expires_at timestamptz NOT NULL,
    CONSTRAINT ck_app_session_method CHECK (auth_method IN ('LOCAL', 'SSO')),
    CONSTRAINT ck_app_session_dates CHECK (
        latest_access_expires_at > issued_at AND refresh_expires_at > issued_at
        AND (revoked_at IS NULL OR revoked_at >= issued_at)
    ),
    CONSTRAINT ck_app_session_refresh CHECK (
        revoked_at IS NOT NULL OR (refresh_secret_hash IS NOT NULL AND btrim(refresh_secret_hash) <> '')
    )
);

CREATE INDEX ix_app_session_account ON app_session (account_id);

CREATE TABLE failed_login (
    failure_id uuid PRIMARY KEY,
    account_id uuid NOT NULL REFERENCES provider_account (account_id),
    failed_at timestamptz NOT NULL
);

CREATE INDEX ix_failed_login_account_time ON failed_login (account_id, failed_at);

-- The guard can survive the deletion of the old account row after a shard move.
CREATE TABLE shard_account_guard (
    account_id uuid PRIMARY KEY,
    generation bigint NOT NULL DEFAULT 0,
    move_id uuid,
    mode text NOT NULL,
    CONSTRAINT ck_shard_account_guard_generation CHECK (generation >= 0),
    CONSTRAINT ck_shard_account_guard_mode CHECK (mode IN ('SERVING', 'FENCED', 'STAGED', 'MOVED', 'RETIRED'))
);

-- A cancellation can be recorded before a provider_account row exists.
CREATE TABLE shard_registration_outcome (
    attempt_id uuid PRIMARY KEY,
    account_id uuid NOT NULL,
    outcome text NOT NULL,
    CONSTRAINT ck_shard_registration_outcome CHECK (outcome IN ('CREATED', 'CANCELLED'))
);

CREATE TABLE outbox_event (
    event_id uuid PRIMARY KEY,
    aggregate_id uuid NOT NULL,
    topic text NOT NULL,
    event_type text NOT NULL,
    payload jsonb NOT NULL,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    published_at timestamptz,
    CONSTRAINT ck_outbox_event_payload CHECK (jsonb_typeof(payload) = 'object'),
    CONSTRAINT ck_outbox_event_type CHECK (btrim(topic) <> '' AND btrim(event_type) <> '')
);

CREATE INDEX ix_outbox_event_pending ON outbox_event (created_at, event_id) WHERE published_at IS NULL;
