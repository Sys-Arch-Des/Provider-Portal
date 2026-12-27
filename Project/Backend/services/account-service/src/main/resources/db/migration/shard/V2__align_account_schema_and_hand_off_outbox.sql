-- V1 reached local databases before shared messaging was wired. Leave its
-- checksum intact and only remove the unused placeholder once it is verified empty.
LOCK TABLE outbox_event IN ACCESS EXCLUSIVE MODE;

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM outbox_event) THEN
        RAISE EXCEPTION 'Legacy account outbox contains rows. Preserve and reconcile them before upgrading.';
    END IF;
END;
$$;

DROP TABLE outbox_event;

ALTER TABLE provider_account
    ADD COLUMN created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    ADD COLUMN updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    ADD COLUMN activated_at timestamptz,
    ADD CONSTRAINT ck_provider_account_phone_format CHECK (phone ~ '^[+][1-9][0-9]{1,14}$');

-- Historical activation times are unknown. Record future activation in the
-- same transaction as the status change and preserve it on later updates.
CREATE FUNCTION stamp_provider_account() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF NEW.account_status = 'ACTIVE' THEN
            NEW.activated_at := coalesce(NEW.activated_at, CURRENT_TIMESTAMP);
        END IF;
    ELSE
        NEW.updated_at := CURRENT_TIMESTAMP;
        IF OLD.account_status = 'PENDING_ACTIVATION' AND NEW.account_status = 'ACTIVE' THEN
            NEW.activated_at := coalesce(NEW.activated_at, CURRENT_TIMESTAMP);
        END IF;
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER stamp_provider_account
    BEFORE INSERT OR UPDATE ON provider_account
    FOR EACH ROW EXECUTE FUNCTION stamp_provider_account();
