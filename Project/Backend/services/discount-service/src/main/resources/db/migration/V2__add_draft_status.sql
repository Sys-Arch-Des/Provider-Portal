-- M2-15: a package can be saved as a draft before it starts (PP-DISCOUNT-S01).
-- DRAFT -> ACTIVE (start) -> CANCELLED (end). Ending still keeps the row, so old quotes can find it.

ALTER TABLE discount_package DROP CONSTRAINT ck_discount_package_status;
ALTER TABLE discount_package
    ADD CONSTRAINT ck_discount_package_status CHECK (status IN ('DRAFT', 'ACTIVE', 'CANCELLED'));

-- New packages start as drafts unless the API starts them straight away.
ALTER TABLE discount_package ALTER COLUMN status SET DEFAULT 'DRAFT';
