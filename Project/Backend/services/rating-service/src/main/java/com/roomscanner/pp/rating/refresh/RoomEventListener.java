package com.roomscanner.pp.rating.refresh;

import com.fasterxml.jackson.databind.JsonNode;
import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.EnvelopeCodec.InvalidEnvelopeException;
import com.roomscanner.pp.messaging.MessageEnvelope;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Reads pp.room.events from the earliest offset and keeps each room's provider in {@code rated_provider} (M2-64
 * review). Only {@code providerId} is read; the room itself does not matter here. Other event types and messages
 * without a provider are dropped. A database that is down is retried ({@link RoomEventErrorHandling}).
 */
@Component
class RoomEventListener {

    static final String TYPE = "room.upserted";

    private static final Logger log = LoggerFactory.getLogger(RoomEventListener.class);

    private final RatedProviders providers;
    private final EnvelopeCodec codec;

    RoomEventListener(RatedProviders providers, EnvelopeCodec codec) {
        this.providers = providers;
        this.codec = codec;
    }

    @KafkaListener(id = "rating-room-events", topics = "${rating.room-events.topic}",
            groupId = "${rating.room-events.group}", autoStartup = "${rating.room-events.enabled:true}",
            properties = "auto.offset.reset=earliest")
    void onMessage(String message) {
        UUID providerId;
        try {
            MessageEnvelope<JsonNode> envelope = codec.decode(message);
            if (!TYPE.equals(envelope.type())) {
                return;
            }
            providerId = UUID.fromString(envelope.payload().path("providerId").asText());
        } catch (InvalidEnvelopeException | IllegalArgumentException e) {
            log.warn("Dropped a message on pp.room.events: {}", e.getMessage());
            return;
        }
        providers.add(providerId);
    }
}
