-- Rating DB (2.7). PP keeps only a cache of CP's statistics; reviews stay at CP (PP-RATING-S01).

CREATE TABLE provider_rating_cache (
    provider_id      UUID          PRIMARY KEY,
    overall_average  NUMERIC(3,2),
    overall_count    INTEGER       NOT NULL DEFAULT 0,
    statistics       JSONB         NOT NULL DEFAULT '{}'::jsonb,
    comments         JSONB         NOT NULL DEFAULT '[]'::jsonb,   -- latest comments CP sent; PP does not keep reviews
    fetched_at       TIMESTAMPTZ   NOT NULL,
    expires_at       TIMESTAMPTZ   NOT NULL,
    CONSTRAINT ck_rating_cache_count      CHECK (overall_count >= 0),
    CONSTRAINT ck_rating_cache_average    CHECK (overall_average IS NULL OR overall_average BETWEEN 1 AND 5),
    -- No ratings yet means a null average, never 0 (contract CP-02: count 0, average null).
    CONSTRAINT ck_rating_cache_no_ratings CHECK ((overall_count = 0) = (overall_average IS NULL)),
    CONSTRAINT ck_rating_cache_expiry     CHECK (expires_at > fetched_at)
);

CREATE TABLE rating_request (
    correlation_id     UUID         PRIMARY KEY,
    provider_id        UUID         NOT NULL,
    provider_platform  TEXT         NOT NULL,
    scope              TEXT         NOT NULL,
    status             TEXT         NOT NULL DEFAULT 'PENDING',
    attempt            INTEGER      NOT NULL DEFAULT 1,
    next_retry_at      TIMESTAMPTZ,
    last_error         TEXT,
    sent_at            TIMESTAMPTZ  NOT NULL DEFAULT now(),
    replied_at         TIMESTAMPTZ,
    CONSTRAINT ck_rating_request_scope   CHECK (scope IN ('STATS', 'REVIEWS')),
    CONSTRAINT ck_rating_request_status  CHECK (status IN ('PENDING', 'SUCCEEDED', 'FAILED')),
    -- First send plus up to three resends (D1).
    CONSTRAINT ck_rating_request_attempt CHECK (attempt BETWEEN 1 AND 4),
    CONSTRAINT ck_rating_request_retry   CHECK (status <> 'PENDING' OR next_retry_at IS NOT NULL),
    -- A request only succeeds when CP's reply arrives.
    CONSTRAINT ck_rating_request_replied CHECK (status <> 'SUCCEEDED' OR replied_at IS NOT NULL),
    CONSTRAINT ck_rating_request_order   CHECK (replied_at IS NULL OR replied_at >= sent_at)
);

-- Logical link to provider_rating_cache on provider_id (REFRESHES). No FK: the first request
-- is saved before any cache row exists.
CREATE INDEX ix_rating_request_provider ON rating_request (provider_id);
-- Lets the retry job find pending requests that are due.
CREATE INDEX ix_rating_request_due ON rating_request (next_retry_at) WHERE status = 'PENDING';
