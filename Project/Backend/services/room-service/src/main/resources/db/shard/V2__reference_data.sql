-- Reference data, the same on every shard. Providers choose from these lists and can't add to them.

-- The squad's two countries are Vietnam and the USA. "hcmc" is the contract's example; the other cities are proposals
-- until the squad agrees the list.
INSERT INTO service_city (city_code, country_code, name, timezone, currency) VALUES
    ('hcmc',        'VN', 'Ho Chi Minh City', 'Asia/Ho_Chi_Minh',    'VND'),
    ('hanoi',       'VN', 'Hanoi',            'Asia/Ho_Chi_Minh',    'VND'),
    ('da-nang',     'VN', 'Da Nang',          'Asia/Ho_Chi_Minh',    'VND'),
    ('new-york',    'US', 'New York',         'America/New_York',    'USD'),
    ('chicago',     'US', 'Chicago',          'America/Chicago',     'USD'),
    ('los-angeles', 'US', 'Los Angeles',      'America/Los_Angeles', 'USD');

INSERT INTO amenity (code, label, source) VALUES
    ('FREE_WIFI',           'Free Wi-Fi',          'ROOM_SRS'),
    ('KITCHEN',             'Kitchen',             'ROOM_SRS'),
    ('WASHING_MACHINE',     'Washing machine',     'ROOM_SRS'),
    ('PETS_ALLOWED',        'Pets allowed',        'ROOM_SRS'),
    ('PRIVATE_BATHROOM',    'Private bathroom',    'SEARCH_SRS'),
    ('AIR_CONDITIONING',    'Air conditioning',    'SEARCH_SRS'),
    ('DISABLED_FACILITIES', 'Disabled facilities', 'SEARCH_SRS');
