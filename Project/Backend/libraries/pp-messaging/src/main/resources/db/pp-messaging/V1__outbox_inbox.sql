-- Owned by pp-messaging (M2-10). A service runs this in every database that holds data it publishes events for:
-- the outbox row must be written in the same transaction as the change, so a sharded service needs one per shard.

CREATE TABLE outbox_event (
    seq              bigint GENERATED ALWAYS AS IDENTITY,   -- publish order
    event_id         uuid         PRIMARY KEY,              -- the envelope's messageId, unchanged by retries
    aggregate_id     varchar(255),                          -- Kafka record key: an opaque business ID, may be null
    topic            varchar(249) NOT NULL,
    event_type       varchar(128) NOT NULL,
    payload          jsonb        NOT NULL,                 -- the whole envelope, so a retry keeps messageId and correlationId
    created_at       timestamptz  NOT NULL DEFAULT now(),
    published_at     timestamptz,
    next_attempt_at  timestamptz  NOT NULL DEFAULT now(),
    publish_attempts integer      NOT NULL DEFAULT 0 CHECK (publish_attempts >= 0),
    last_error       text
);

CREATE UNIQUE INDEX outbox_event_seq_idx ON outbox_event (seq);
CREATE INDEX outbox_event_unpublished_idx ON outbox_event (seq) WHERE published_at IS NULL;

-- Messages already handled, per consumer. message_id is varchar because the contract calls IDs opaque strings.
CREATE TABLE inbox_message (
    consumer     varchar(128) NOT NULL,
    message_id   varchar(128) NOT NULL,
    message_type varchar(128) NOT NULL,
    received_at  timestamptz  NOT NULL DEFAULT now(),
    PRIMARY KEY (consumer, message_id)
);
