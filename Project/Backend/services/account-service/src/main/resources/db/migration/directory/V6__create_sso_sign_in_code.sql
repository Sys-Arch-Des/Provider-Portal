-- After Google sign-in (M2-54a) the browser returns to the web app with a one-time code, and the web app exchanges
-- it for the session tokens. The code is kept here so any copy of the service can answer, and it can be used once.
-- V5 belongs to the country transfer (M2-28c). Expired rows are removed when the next code is saved.
CREATE TABLE sso_sign_in_code (
    code_hash text PRIMARY KEY,
    browser_hash text NOT NULL,
    issuer text NOT NULL,
    subject text NOT NULL,
    expires_at timestamptz NOT NULL,
    CONSTRAINT ck_sso_sign_in_code_hashes CHECK (btrim(code_hash) <> '' AND btrim(browser_hash) <> ''),
    CONSTRAINT ck_sso_sign_in_code_identity CHECK (btrim(issuer) <> '' AND btrim(subject) <> '')
);

CREATE INDEX ix_sso_sign_in_code_expiry ON sso_sign_in_code (expires_at);
