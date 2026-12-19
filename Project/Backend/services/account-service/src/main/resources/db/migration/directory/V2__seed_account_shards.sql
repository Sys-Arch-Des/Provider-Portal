INSERT INTO country (country_code, display_name)
VALUES ('VN', 'Vietnam'), ('AU', 'Australia');

INSERT INTO shard (shard_id, destination_ref, is_default)
VALUES (1, 'shard-1', true), (2, 'shard-2', false);

INSERT INTO residence_shard_map (country_code, shard_id)
VALUES ('VN', 1), ('AU', 2);
