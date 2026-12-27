-- Databases of each PP service (database-per-service). Runs once, when the postgres volume is first created.
CREATE DATABASE account;
-- Room: a directory and one shard per squad country.
CREATE DATABASE room_directory;
CREATE DATABASE room_vn;
CREATE DATABASE room_us;
-- Search: a directory and one database per squad country (M2-35b).
CREATE DATABASE search_directory;
CREATE DATABASE search_vn;
CREATE DATABASE search_us;
-- Booking: a directory and two shards (M2-12).
CREATE DATABASE booking_directory;
CREATE DATABASE booking_shard_1;
CREATE DATABASE booking_shard_2;
CREATE DATABASE rating;
CREATE DATABASE discount;
CREATE DATABASE pms;
CREATE DATABASE event;
