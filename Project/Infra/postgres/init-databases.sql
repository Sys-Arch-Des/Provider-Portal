-- Databases of each PP service (database-per-service). Runs once, when the postgres volume is first created.
CREATE DATABASE account;
-- Room: a directory and one shard per squad country.
CREATE DATABASE room_directory;
CREATE DATABASE room_vn;
CREATE DATABASE room_us;
CREATE DATABASE search;
CREATE DATABASE booking;
CREATE DATABASE rating;
CREATE DATABASE discount;
CREATE DATABASE pms;
CREATE DATABASE event;
