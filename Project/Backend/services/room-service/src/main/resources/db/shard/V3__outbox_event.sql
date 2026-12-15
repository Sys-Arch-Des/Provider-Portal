-- Transactional outbox: written in the same transaction as the change, published on Kafka afterwards.
CREATE TABLE outbox_event (
    event_id      uuid         PRIMARY KEY,
    aggregate_id  uuid         NOT NULL,
    topic         varchar(100) NOT NULL,
    event_type    varchar(64)  NOT NULL,
    payload       jsonb        NOT NULL,
    created_at    timestamptz  NOT NULL,
    published_at  timestamptz
);
CREATE INDEX outbox_event_unpublished_idx ON outbox_event (created_at) WHERE published_at IS NULL;
