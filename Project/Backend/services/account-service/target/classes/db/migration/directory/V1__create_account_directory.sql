CREATE TABLE country (
    country_code text PRIMARY KEY,
    display_name text NOT NULL,
    CONSTRAINT ck_country_code CHECK (country_code ~ '^[A-Z]{2}$')
);

CREATE TABLE shard (
    shard_id smallint PRIMARY KEY,
    destination_ref text NOT NULL UNIQUE,
    is_default boolean NOT NULL DEFAULT false,
    CONSTRAINT ck_shard_id CHECK (shard_id > 0),
    CONSTRAINT ck_shard_destination CHECK (btrim(destination_ref) <> '')
);

CREATE UNIQUE INDEX uq_shard_default ON shard (is_default) WHERE is_default;

CREATE TABLE residence_shard_map (
    country_code text PRIMARY KEY REFERENCES country (country_code),
    shard_id smallint NOT NULL REFERENCES shard (shard_id)
);

CREATE TABLE registration_attempt (
    attempt_id uuid PRIMARY KEY,
    attempt_token_hash text NOT NULL,
    auth_method text NOT NULL,
    status text NOT NULL,
    accepted_fields jsonb,
    pending_password_hash text,
    sso_issuer text,
    sso_subject text,
    started_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ck_registration_attempt_token CHECK (btrim(attempt_token_hash) <> ''),
    CONSTRAINT ck_registration_attempt_method CHECK (auth_method IN ('LOCAL', 'SSO')),
    CONSTRAINT ck_registration_attempt_status CHECK (status IN ('STARTED', 'PENDING', 'COMPLETE', 'CANCELLED')),
    CONSTRAINT ck_registration_attempt_fields CHECK (jsonb_typeof(accepted_fields) = 'object'),
    CONSTRAINT ck_registration_attempt_sso_pair CHECK (
        (sso_issuer IS NULL AND sso_subject IS NULL)
        OR (sso_issuer IS NOT NULL AND sso_subject IS NOT NULL
            AND btrim(sso_issuer) <> '' AND btrim(sso_subject) <> '')
    ),
    CONSTRAINT ck_registration_attempt_credentials CHECK (
        (auth_method = 'LOCAL' AND sso_issuer IS NULL)
        OR (auth_method = 'SSO' AND pending_password_hash IS NULL
            AND (status NOT IN ('STARTED', 'PENDING') OR sso_issuer IS NOT NULL))
    )
);

CREATE UNIQUE INDEX uq_registration_attempt_open_sso
    ON registration_attempt (sso_issuer, sso_subject)
    WHERE auth_method = 'SSO' AND status IN ('STARTED', 'PENDING');

CREATE TABLE account_placement (
    account_id uuid PRIMARY KEY,
    shard_id smallint NOT NULL REFERENCES shard (shard_id),
    registration_attempt_id uuid NOT NULL UNIQUE REFERENCES registration_attempt (attempt_id),
    status text NOT NULL,
    reserved_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ck_account_placement_status CHECK (status IN ('RESERVED', 'PLACED'))
);

CREATE INDEX ix_account_placement_pending
    ON account_placement (reserved_at) WHERE status = 'RESERVED';

CREATE TABLE login_directory_entry (
    identifier_type text NOT NULL,
    identifier_value text NOT NULL,
    account_id uuid NOT NULL REFERENCES account_placement (account_id),
    state text NOT NULL,
    change_id uuid,
    PRIMARY KEY (identifier_type, identifier_value),
    CONSTRAINT ck_login_directory_type CHECK (identifier_type IN ('EMAIL', 'PHONE')),
    CONSTRAINT ck_login_directory_value CHECK (btrim(identifier_value) <> ''),
    CONSTRAINT ck_login_directory_state CHECK (state IN ('RESERVED', 'CURRENT'))
);

CREATE INDEX ix_login_directory_account ON login_directory_entry (account_id);

CREATE UNIQUE INDEX uq_login_directory_current
    ON login_directory_entry (account_id, identifier_type) WHERE state = 'CURRENT';

CREATE TABLE sso_identity (
    issuer text NOT NULL,
    subject text NOT NULL,
    account_id uuid NOT NULL UNIQUE REFERENCES account_placement (account_id),
    PRIMARY KEY (issuer, subject),
    CONSTRAINT ck_sso_identity_subject CHECK (btrim(issuer) <> '' AND btrim(subject) <> '')
);

CREATE TABLE account_move (
    move_id uuid PRIMARY KEY,
    account_id uuid NOT NULL REFERENCES account_placement (account_id),
    requested_country text NOT NULL REFERENCES country (country_code),
    source_shard_id smallint NOT NULL REFERENCES shard (shard_id),
    destination_shard_id smallint NOT NULL REFERENCES shard (shard_id),
    generation bigint NOT NULL,
    state text NOT NULL,
    UNIQUE (account_id, generation),
    CONSTRAINT ck_account_move_distinct_shards CHECK (source_shard_id <> destination_shard_id),
    CONSTRAINT ck_account_move_generation CHECK (generation > 0),
    CONSTRAINT ck_account_move_state CHECK (
        state IN ('REQUESTED', 'FENCED', 'COPIED', 'SWITCHED', 'CLEANED', 'ROLLING_BACK', 'ROLLED_BACK')
    )
);

CREATE UNIQUE INDEX uq_account_move_unfinished
    ON account_move (account_id) WHERE state NOT IN ('CLEANED', 'ROLLED_BACK');
