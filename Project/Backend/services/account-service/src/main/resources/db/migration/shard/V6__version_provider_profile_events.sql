-- M2-67: the version of the provider's last event for Search (name, category and logo). 0: nothing published yet, so
-- ProviderProfileEvents publishes every account from before this change. It is not provider_account.version, which a logo
-- upload does not change. The column moves with the account, so the version keeps rising on the next shard.
ALTER TABLE provider_account
    ADD COLUMN event_version bigint NOT NULL DEFAULT 0,
    ADD CONSTRAINT ck_provider_account_event_version CHECK (event_version >= 0);

CREATE INDEX ix_provider_account_unpublished ON provider_account (account_id)
    WHERE event_version = 0 AND account_status = 'ACTIVE';
