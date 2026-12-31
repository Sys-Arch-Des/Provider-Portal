-- M2-28d: the processed logo, a WebP that fits in 256 x 256, served at
-- /api/v1/providers/{account_id}/logo/{logo_id}.webp. An upload replaces the account's row and
-- provider_account.logo in one transaction, so a failed upload keeps the current logo.
CREATE TABLE provider_logo (
    logo_id    uuid        PRIMARY KEY,
    account_id uuid        NOT NULL UNIQUE REFERENCES provider_account (account_id),
    content    bytea       NOT NULL CHECK (octet_length(content) BETWEEN 1 AND 262144),
    width      integer     NOT NULL CHECK (width BETWEEN 1 AND 256),
    height     integer     NOT NULL CHECK (height BETWEEN 1 AND 256),
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);
