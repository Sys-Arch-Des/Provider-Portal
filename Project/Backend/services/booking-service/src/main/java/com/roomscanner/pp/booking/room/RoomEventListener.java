package com.roomscanner.pp.booking.room;

import com.fasterxml.jackson.databind.JsonNode;
import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.EnvelopeCodec.InvalidEnvelopeException;
import com.roomscanner.pp.messaging.MessageEnvelope;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Reads the pp-messaging envelope on pp.room.events and hands room.upserted payloads to the RoomSnapshotApi.
 * Other event types are ignored. A message that is not a valid envelope or has an incomplete payload is logged and
 * dropped, so one bad message cannot block the partition; database errors still propagate and Kafka redelivers.
 */
@Component
class RoomEventListener {

    private static final Logger log = LoggerFactory.getLogger(RoomEventListener.class);

    private final RoomSnapshotApi roomSnapshots;
    private final EnvelopeCodec codec;

    RoomEventListener(RoomSnapshotApi roomSnapshots, EnvelopeCodec codec) {
        this.roomSnapshots = roomSnapshots;
        this.codec = codec;
    }

    @KafkaListener(topics = "${booking.room-events.topic}", groupId = "${booking.room-events.group}")
    void onMessage(String message) {
        MessageEnvelope<JsonNode> envelope;
        RoomUpserted room;
        try {
            envelope = codec.decode(message);
            if (!RoomUpserted.TYPE.equals(envelope.type())) {
                return;
            }
            room = codec.convert(envelope.payload(), RoomUpserted.class);
        } catch (InvalidEnvelopeException e) {
            log.warn("Dropped a message on pp.room.events: {}", e.getMessage());
            return;
        }
        try {
            roomSnapshots.apply(room);
        } catch (UncategorizedSQLException failure) {
            // Retry only a database that is temporarily unavailable; a deterministic SQL error is set aside.
            if (TemporarySqlStates.isTemporary(failure.getSQLException())) {
                throw new TransientDataAccessResourceException("Room snapshot write temporarily failed", failure);
            }
            throw failure;
        }
    }
}
