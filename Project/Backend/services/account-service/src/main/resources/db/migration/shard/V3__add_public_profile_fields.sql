-- Public profile fields for SRS 2.3 (M2-28a). Registration does not collect them, so they stay
-- nullable: an account has no city, category or logo until the provider sets them on the Profile page.
ALTER TABLE provider_account
    ADD COLUMN display_name text,
    ADD COLUMN city text,
    ADD COLUMN category text,
    -- Written by the logo upload (M2-28d): {"url", "width", "height", "sizeBytes"}.
    ADD COLUMN logo jsonb,
    ADD CONSTRAINT ck_provider_account_display_name CHECK (display_name IS NULL OR btrim(display_name) <> ''),
    ADD CONSTRAINT ck_provider_account_city CHECK (city IS NULL OR btrim(city) <> ''),
    ADD CONSTRAINT ck_provider_account_category
        CHECK (category IS NULL OR category IN ('RESORT', 'HOTEL', 'MOTEL_HOSTEL', 'HOMESTAY')),
    ADD CONSTRAINT ck_provider_account_logo CHECK (logo IS NULL OR jsonb_typeof(logo) = 'object');
