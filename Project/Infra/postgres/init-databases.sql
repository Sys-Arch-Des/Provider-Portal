-- One database per PP service (database-per-service). Runs once, when the postgres volume is first created.
CREATE DATABASE account;
CREATE DATABASE room;
CREATE DATABASE search;
CREATE DATABASE booking;
CREATE DATABASE rating;
CREATE DATABASE discount;
CREATE DATABASE pms;
CREATE DATABASE event;
