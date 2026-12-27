-- The newest room event applied to a room. It stays after the room is archived, so a late older event cannot bring the
-- room back.
ALTER TABLE room_route ADD COLUMN source_version bigint NOT NULL DEFAULT 0;

-- A room event that could not be applied and was set aside, so one bad event does not stop the ones behind it and
-- nothing is lost: the payload is kept to be applied again after the cause is fixed.
CREATE TABLE room_event_failure (
    failure_id       bigserial    PRIMARY KEY,
    topic            varchar(249) NOT NULL,
    kafka_partition  int          NOT NULL,
    kafka_offset     bigint       NOT NULL,
    record_key       varchar(255),
    payload          text         NOT NULL,
    error            text         NOT NULL,
    failed_at        timestamptz  NOT NULL DEFAULT now(),
    UNIQUE (topic, kafka_partition, kafka_offset)
);
