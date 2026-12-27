-- Note: gen_random_uuid() is built into PostgreSQL 13+.
-- On PostgreSQL < 13, enable: CREATE EXTENSION IF NOT EXISTS pgcrypto;
CREATE TYPE event_request_status AS ENUM (
    PENDING
);
CREATE TABLE event_request (
    correlation_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),

    favorite_id UUID NOT NULL,
    event_id UUID NOT NULL,

    event_city VARCHAR(255) NOT NULL,
    event_name VARCHAR(255) NOT NULL,
    request_topic VARCHAR(255) NOT NULL,
    city_code VARCHAR(50) NOT NULL,
    country_code VARCHAR(10) NOT NULL,
   
    
    attempt int NOT NULL DEFAULT 1,
    status event_request_status NOT NULL DEFAULT 'PENDING',

    event_starts_at TIMESTAMPTZ NOT NULL,
    event_ends_at TIMESTAMPTZ NOT NULL,

    error_code VARCHAR(100),
    error_message TEXT,

    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    
    published_at TIMESTAMPTZ NOT NULL,
    
    search_link VARCHAR(255) NOT NULL,
    
    CONSTRAINT chk_event_dates CHECK (event_starts_at < event_ends_at OR event_ends_at IS NULL),
    CONSTRAINT chk_event_request_attempt CHECK (attempt >= 1),
    CONSTRAINT chk_event_request_city CHECK (TRIM(event_city) <> ''),
    CONSTRAINT chk_event_request_country CHECK (TRIM(country_code) <> ''),
    

)

CREATE TABLE event_message(   
        message_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
        correlation_id UUID NOT NULL UNIQUE REFERENCES event_request(correlation_id),
        message_type VARCHAR(255) NOT NULL DEFAULT 'event.suggestions.response',
        
        event_id UUID NOT NULL,
        favorite_id UUID NOT NULL,
        
        event_topic VARCHAR(255) NOT NULL,
        event_name VARCHAR(255) NOT NULL,
        event_city VARCHAR(255) NOT NULL,
        event_address VARCHAR(255) NOT NULL,
        event_description text NOT NULL,
        country_code VARCHAR(10) NOT NULL,

        event_starts_at TIMESTAMPTZ NOT NULL,
        event_ends_at TIMESTAMPTZ NOT NULL,

        providers jsonb NOT NULL,
        search_link text NOT NULL,
        
        published_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),

        CONSTRAINT chk_message_event_dates CHECK (event_starts_at < event_ends_at OR event_ends_at IS NULL),
        CONSTRAINT chk_providers_array CHECK (jsonb_typeof(providers) = 'array'),
        CONSTRAINT chk_event_message_country CHECK (TRIM(country_code) <> ''),
        CONSTRAINT chk_event_message_city CHECK (TRIM(event_city) <> ''),
        CONSTRAINT chk_providers_array_two_or_less CHECK (jsonb_array_length(providers) < 3)
);

CREATE TABLE event_inbox (
    message_id UUID PRIMARY KEY,
    correlation_id UUID NOT NULL,
    message_type VARCHAR(100) NOT NULL,
    received_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    processed_at TIMESTAMPTZ,
    processing_status VARCHAR(30) NOT NULL DEFAULT 'RECEIVED'
);

CREATE TABLE event_outbox (
    outbox_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),

    message_id UUID NOT NULL UNIQUE,
    correlation_id UUID NOT NULL,

    topic VARCHAR(255) NOT NULL,
    message_type VARCHAR(100) NOT NULL,
    payload JSONB NOT NULL,

    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    published_at TIMESTAMPTZ,

    status VARCHAR(30) NOT NULL DEFAULT 'PENDING'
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