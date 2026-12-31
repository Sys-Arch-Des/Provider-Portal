package com.roomscanner.pp.search.rating;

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
 * Reads pp.rating.events and hands provider.rating.updated payloads to the projector (M2-64). Other event types are
 * ignored. A message that is not a valid envelope or has an invalid payload is logged and dropped. While a search
 * database is down the event is tried again until it works, as for room events (RoomEventErrorHandling).
 */
@Component
class RatingEventListener {

    static final String LISTENER_ID = "search-rating-events";

    private static final Logger log = LoggerFactory.getLogger(RatingEventListener.class);

    private final ProviderRatingProjector projector;
    private final EnvelopeCodec codec;

    RatingEventListener(ProviderRatingProjector projector, EnvelopeCodec codec) {
        this.projector = projector;
        this.codec = codec;
    }

    // From the earliest offset, so a new Search group reads the ratings published before it started.
    @KafkaListener(id = LISTENER_ID, topics = "${search.rating-events.topic}", groupId = "${search.rating-events.group}",
            properties = "auto.offset.reset=earliest")
    void onMessage(String message) {
        ProviderRatingUpdated rating;
        try {
            MessageEnvelope<JsonNode> envelope = codec.decode(message);
            if (!ProviderRatingUpdated.TYPE.equals(envelope.type())) {
                return;
            }
            rating = codec.convert(envelope.payload(), ProviderRatingUpdated.class);
        } catch (InvalidEnvelopeException e) {
            log.warn("Dropped a message on pp.rating.events: {}", e.getMessage());
            return;
        }
        try {
            projector.apply(rating);
        } catch (UncategorizedSQLException failure) {
            if (TemporarySqlStates.isTemporary(failure.getSQLException())) {
                throw new TransientDataAccessResourceException("Search rating write temporarily failed", failure);
            }
            throw failure;
        }
    }
}
