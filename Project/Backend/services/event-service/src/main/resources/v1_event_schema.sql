-- Note: gen_random_uuid() is built into PostgreSQL 13+.
-- On PostgreSQL < 13, enable: CREATE EXTENSION IF NOT EXISTS pgcrypto;
CREATE TYPE event_request_status AS ENUM (
    
);
CREATE TABLE event_request (
    correlation_id uuid PRIMARY KEY DEFAULT gen_random_uuid(),

    favorite_id uuid NOT NULL,
    event_id UUID NOT NULL,

    event_city varchar(255) NOT NULL,
    event_name varchar(255) NOT NULL,
    request_topic varchar(255) NOT NULL,
    city_code varchar(50) NOT NULL,
    country_code varchar(10) NOT NULL,
    
    attempt int NOT NULL DEFAULT 1,
    status event_request_status NOT NULL DEFAULT 'PENDING',

    event_starts_at TIMESTAMPZ NOT NULL,
    event_ends_at TIMESTAMPZ,

    error_code VARCHAR(100),
    error_message TEXT,

    created_at TIMESTAMPZ NOT NULL DEFAULT NOW(),
    
    published_at TIMESTAMPZ NOT NULL,
    
    search_link varchar(255) NOT NULL,
    
    CONSTRAINT chk_event_dates CHECK (event_starts_at < event_ends_at OR event_ends_at IS NULL),
    CONSTRAINT chk_event_request_attempt CHECK (attempt >= 1)
);

CREATE TABLE event_message(   
        message_id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
        correlation_id uuid NOT NULL UNIQUE FOREIGN KEY REFERENCES event_request(correlation_id),
        message_type varchar(255) NOT NULL DEFAULT 'event.suggestion.response',
        
        event_id UUID NOT NULL,
        favorite_id uuid NOT NULL,

        event_topic varchar(255) NOT NULL,
        event_name varchar(255) NOT NULL,
        event_city varchar(255) NOT NULL,
        event_address varchar(255) NOT NULL,
        event_description text NOT NULL,

        event_starts_at TIMESTAMPZ NOT NULL,
        event_ends_at TIMESTAMPZ NOT NULL,

        top_providers jsonb NOT NULL,
        search_link text NOT NULL,
        
        published_at TIMESTAMPZ NOT NULL DEFAULT NOW(),

        CONSTRAINT chk_message_event_dates CHECK (event_starts_at < event_ends_at OR event_ends_at IS NULL),
        CONSTRAINT chk_top_providers_array CHECK (jsonb_typeof(top_providers) = 'array')
);

