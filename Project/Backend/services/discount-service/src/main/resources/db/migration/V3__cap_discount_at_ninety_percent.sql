-- D23 in PP contract v0.6.1 (agreed with CP): a package gives at most 90 %.
-- The API checks the same limit (PackageRequest, PackageDraftRequest).

-- A draft never ran, so no guest or quote has seen it: it is lowered to 90 % and stays a draft,
-- so the provider can still check it and start it.
UPDATE discount_package
   SET discount_percent = 90, updated_at = now()
 WHERE status = 'DRAFT' AND discount_percent > 90;

-- A running package cannot be edited, and above 90 % it may no longer be quoted, so it is ended the way
-- POST /packages/{id}/end ends one: its rooms are freed (they quote at full price from then on),
-- then the row becomes CANCELLED with cancelled_at set.
DELETE FROM room_policy
 WHERE package_id IN (SELECT package_id FROM discount_package WHERE status = 'ACTIVE' AND discount_percent > 90);
UPDATE discount_package
   SET status = 'CANCELLED', cancelled_at = now(), updated_at = now()
 WHERE status = 'ACTIVE' AND discount_percent > 90;

-- An ended package keeps its old percentage, because quotes and bookings that froze it must still find it.
ALTER TABLE discount_package DROP CONSTRAINT ck_discount_package_percent;
ALTER TABLE discount_package
    ADD CONSTRAINT ck_discount_package_percent
        CHECK (discount_percent > 0 AND (discount_percent <= 90 OR status = 'CANCELLED'));
