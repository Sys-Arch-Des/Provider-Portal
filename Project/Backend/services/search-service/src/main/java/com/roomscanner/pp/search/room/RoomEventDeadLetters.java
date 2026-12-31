package com.roomscanner.pp.search.room;

import com.roomscanner.pp.search.shard.SearchDatabases;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.listener.ConsumerRecordRecoverer;

/**
 * Keeps a room, rating or profile event that could not be applied in the directory (room_event_failure, with its
 * topic) and lets the listener go on.
 * If this insert fails too (the directory is down), the exception tells the error handler the event is not recovered,
 * so Kafka delivers it again instead of losing it.
 */
class RoomEventDeadLetters implements ConsumerRecordRecoverer {

    private static final Logger log = LoggerFactory.getLogger(RoomEventDeadLetters.class);

    private final SearchDatabases databases;

    RoomEventDeadLetters(SearchDatabases databases) {
        this.databases = databases;
    }

    @Override
    public void accept(ConsumerRecord<?, ?> record, Exception failure) {
        Throwable cause = rootCause(failure);
        databases.directory().update("""
                INSERT INTO room_event_failure (topic, kafka_partition, kafka_offset, record_key, payload, error)
                VALUES (?, ?, ?, ?, ?, ?)
                ON CONFLICT (topic, kafka_partition, kafka_offset) DO NOTHING
                """, record.topic(), record.partition(), record.offset(), record.key(), String.valueOf(record.value()),
                cause.getClass().getSimpleName() + ": " + cause.getMessage());
        log.error("Set aside the event at {}-{}@{} in room_event_failure: {}", record.topic(), record.partition(),
                record.offset(), cause.toString());
    }

    private static Throwable rootCause(Throwable failure) {
        Throwable cause = failure;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        return cause;
    }
}
