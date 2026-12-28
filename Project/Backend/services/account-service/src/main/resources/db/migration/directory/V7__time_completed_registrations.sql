-- The registration token of a Google user signs in again only shortly after the account is created (M2-54b), so a
-- lost answer can be repeated. Registrations completed before this migration have no time and cannot be repeated.
ALTER TABLE registration_attempt ADD COLUMN completed_at timestamptz;
