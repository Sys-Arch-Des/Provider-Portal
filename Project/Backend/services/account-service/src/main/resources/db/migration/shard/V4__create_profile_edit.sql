-- One row per applied profile edit (M2-28b), keyed by the client's Idempotency-Key.
-- A repeat with the same body returns the stored response; a different body is refused.
-- No foreign key: a shard move (M2-28c) copies these rows with the account.
CREATE TABLE profile_edit (
    account_id uuid NOT NULL,
    idempotency_key uuid NOT NULL,
    request_hash text NOT NULL,
    response jsonb NOT NULL,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (account_id, idempotency_key),
    CONSTRAINT ck_profile_edit_hash CHECK (btrim(request_hash) <> ''),
    CONSTRAINT ck_profile_edit_response CHECK (jsonb_typeof(response) = 'object')
);
