-- D23 in PP contract v0.6.1 (agreed with CP): a package gives at most 90 %, so a quote's totalAmount never
-- reaches 0 (PayPal and VNPAY cannot charge 0). The API checks the same limit (PackageRequest, PackageDraftRequest).

-- A draft or running package above 90 % may no longer be quoted, so it is ended here, the way
-- POST /packages/{id}/end ends one: its rooms are freed, then the row becomes CANCELLED with cancelled_at set.
DELETE FROM room_policy
 WHERE package_id IN (SELECT package_id FROM discount_package WHERE discount_percent > 90 AND status <> 'CANCELLED');
UPDATE discount_package
   SET status = 'CANCELLED', cancelled_at = now(), updated_at = now()
 WHERE discount_percent > 90 AND status <> 'CANCELLED';

-- An ended package keeps its old percentage, because quotes and bookings that froze it must still find it.
ALTER TABLE discount_package DROP CONSTRAINT ck_discount_package_percent;
ALTER TABLE discount_package
    ADD CONSTRAINT ck_discount_package_percent
        CHECK (discount_percent > 0 AND (discount_percent <= 90 OR status = 'CANCELLED'));
