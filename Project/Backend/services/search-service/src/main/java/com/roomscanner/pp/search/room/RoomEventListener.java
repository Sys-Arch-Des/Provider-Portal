package com.roomscanner.pp.search.room;

import com.fasterxml.jackson.databind.JsonNode;
import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.EnvelopeCodec.InvalidEnvelopeException;
import com.roomscanner.pp.messaging.MessageEnvelope;
import com.roomscanner.pp.search.shard.TemporarySqlStates;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Reads pp.room.events and hands room.upserted payloads to the projector. Other event types are ignored. A message that
 * is not a valid envelope or has an incomplete payload is logged and dropped. What happens to an event that cannot be
 * applied is in {@link RoomEventErrorHandling}.
 */
@Component
class RoomEventListener {

    private static final Logger log = LoggerFactory.getLogger(RoomEventListener.class);

    private final RoomListingProjector projector;
    private final EnvelopeCodec codec;

    RoomEventListener(RoomListingProjector projector, EnvelopeCodec codec) {
        this.projector = projector;
        this.codec = codec;
    }

    @KafkaListener(topics = "${search.room-events.topic}", groupId = "${search.room-events.group}")
    void onMessage(String message) {
        RoomUpserted room;
        try {
            MessageEnvelope<JsonNode> envelope = codec.decode(message);
            if (!RoomUpserted.TYPE.equals(envelope.type())) {
                return;
            }
            room = codec.convert(envelope.payload(), RoomUpserted.class);
        } catch (InvalidEnvelopeException e) {
            log.warn("Dropped a message on pp.room.events: {}", e.getMessage());
            return;
        }
        try {
            projector.apply(room);
        } catch (UncategorizedSQLException failure) {
            // Retry only a database that is temporarily unavailable; a deterministic SQL error is set aside.
            if (TemporarySqlStates.isTemporary(failure.getSQLException())) {
                throw new TransientDataAccessResourceException("Search listing write temporarily failed", failure);
            }
            throw failure;
        }
    }
}
