-- M2-77: the Rating Service sends the average with two decimals. With one, 4.64 and 4.55 were both 4.6, and the
-- provider ID decided their order. The check (0 to 5) of V1 stays.
ALTER TABLE search_provider_rating ALTER COLUMN overall_rating TYPE numeric(3,2);
