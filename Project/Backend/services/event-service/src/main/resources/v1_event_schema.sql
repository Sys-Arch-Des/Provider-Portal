-- Note: gen_random_uuid() is built into PostgreSQL 13+.
-- On PostgreSQL < 13, enable: CREATE EXTENSION IF NOT EXISTS pgcrypto;
CREATE TYPE event_request_status AS ENUM (
    'PENDING', 'SUCCEEDED', 'FAILED'
);
CREATE TABLE event_request (
    correlation_id VARCHAR(128) PRIMARY KEY DEFAULT gen_random_uuid(),

    favorite_id VARCHAR(128) NOT NULL,
    event_id VARCHAR(128) NOT NULL,

    event_city VARCHAR(255) NOT NULL,
    event_name VARCHAR(255) NOT NULL,
    topic VARCHAR(249) NOT NULL,
    city_code VARCHAR(50) NOT NULL,
    country_code VARCHAR(10) NOT NULL,
   
    event_starts_at TIMESTAMPTZ NOT NULL,
    event_ends_at TIMESTAMPTZ NOT NULL,
    
    attempt INTEGER NOT NULL DEFAULT 1,
    status TEXT NOT NULL DEFAULT 'PENDING',
    error_code VARCHAR(100),
    error_message TEXT,

    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(), 
    published_at TIMESTAMPTZ NOT NULL,
    search_link TEXT NOT NULL,

    CONSTRAINT chk_event_dates CHECK (event_starts_at < event_ends_at OR event_ends_at IS NULL),
    CONSTRAINT chk_event_request_attempt CHECK (attempt >= 1),
    CONSTRAINT ck_event_request_status CHECK (status IN ('PENDING', 'SUCCEEDED', 'FAILED')),
    CONSTRAINT chk_event_request_city CHECK (TRIM(event_city) <> ''),
    CONSTRAINT chk_event_request_country CHECK (TRIM(country_code) <> ''),
    CONSTRAINT chk__event_request_city_code CHECK (TRIM(city_code) <> '')
    

);

CREATE TABLE event_message(   
        message_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
        correlation_id VARCHAR(128) NOT NULL UNIQUE REFERENCES event_request(correlation_id),
        
        
        event_topic VARCHAR(249) NOT NULL,
        event_name VARCHAR(255) NOT NULL,
        event_city VARCHAR(255) NOT NULL,
    

        event_starts_at TIMESTAMPTZ NOT NULL,
        event_ends_at TIMESTAMPTZ NOT NULL,

        providers JSONB NOT NULL,
        search_link TEXT NOT NULL,
        
        published_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),

        CONSTRAINT chk_message_event_dates CHECK (event_starts_at < event_ends_at OR event_ends_at IS NULL),
        CONSTRAINT chk_event_message_country CHECK (TRIM(country_code) <> ''),
        CONSTRAINT chk_event_message_city CHECK (TRIM(event_city) <> ''),
        CONSTRAINT ck_event_message_providers CHECK (
        CASE WHEN jsonb_typeof(top_providers) = 'array' THEN jsonb_array_length(top_providers) <= 2 ELSE FALSE END)
);


-- Find requests belonging to a favourite
CREATE INDEX idx_event_request_favorite_id ON event_request(favorite_id);

-- Find pending requests for processing
CREATE INDEX idx_event_request_pending ON event_request(created_at) WHERE status = 'PENDING';

-- Retrieve responses by publication time
CREATE INDEX idx_event_message_published_at ON event_message(published_at);

-- Find requests belonging to an event
CREATE INDEX idx_event_request_event_id ON event_request(event_id);

CREATE INDEX idx_event_outbox_pending ON event_outbox(created_at) WHERE status = 'PENDING';