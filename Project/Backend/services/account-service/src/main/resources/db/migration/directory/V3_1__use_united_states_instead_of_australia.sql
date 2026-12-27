-- The squad's two countries are Vietnam and the USA (#203), the same pair as Room Service. V2 seeded Australia.
-- Shard 2 now serves US. Accounts already placed there keep their shard and their recorded country.
-- The foreign key on account_move stops this migration if a move to Australia was ever requested.
INSERT INTO country (country_code, display_name) VALUES ('US', 'United States');

INSERT INTO residence_shard_map (country_code, shard_id)
SELECT 'US', shard_id FROM residence_shard_map WHERE country_code = 'AU';

DELETE FROM residence_shard_map WHERE country_code = 'AU';
DELETE FROM country WHERE country_code = 'AU';
