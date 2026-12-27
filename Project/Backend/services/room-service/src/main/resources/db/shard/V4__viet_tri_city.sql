-- Viet Tri, Phu Tho, where Team 14's example event (Hung King's Temple Festival) takes place (issue #271).
-- A new migration, not an edit of V2: Flyway refuses to start a service whose applied migration has changed.
INSERT INTO service_city (city_code, country_code, name, timezone, currency) VALUES
    ('viet-tri', 'VN', 'Viet Tri, Phu Tho', 'Asia/Ho_Chi_Minh', 'VND');
