package com.roomscanner.pp.search.profile;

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
 * Reads pp.profile.events and hands provider.profile.updated payloads to the projector (M2-67). Other event types are
 * ignored. A message that is not a valid envelope or has an incomplete payload is logged and dropped. While a search
 * database is down the event is tried again until it works, as for room events (RoomEventErrorHandling).
 */
@Component
class ProfileEventListener {

    static final String LISTENER_ID = "search-profile-events";

    private static final Logger log = LoggerFactory.getLogger(ProfileEventListener.class);

    private final ProviderProfileProjector projector;
    private final EnvelopeCodec codec;

    ProfileEventListener(ProviderProfileProjector projector, EnvelopeCodec codec) {
        this.projector = projector;
        this.codec = codec;
    }

    // From the earliest offset, so a new Search group reads the profiles published before it started.
    @KafkaListener(id = LISTENER_ID, topics = "${search.profile-events.topic}",
            groupId = "${search.profile-events.group}", properties = "auto.offset.reset=earliest")
    void onMessage(String message) {
        ProviderProfileUpdated profile;
        try {
            MessageEnvelope<JsonNode> envelope = codec.decode(message);
            if (!ProviderProfileUpdated.TYPE.equals(envelope.type())) {
                return;
            }
            profile = codec.convert(envelope.payload(), ProviderProfileUpdated.class);
        } catch (InvalidEnvelopeException e) {
            log.warn("Dropped a message on pp.profile.events: {}", e.getMessage());
            return;
        }
        try {
            projector.apply(profile);
        } catch (UncategorizedSQLException failure) {
            if (TemporarySqlStates.isTemporary(failure.getSQLException())) {
                throw new TransientDataAccessResourceException("Search profile write temporarily failed", failure);
            }
            throw failure;
        }
    }
}
