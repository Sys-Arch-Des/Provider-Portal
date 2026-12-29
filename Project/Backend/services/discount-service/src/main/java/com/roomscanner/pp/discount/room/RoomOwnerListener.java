package com.roomscanner.pp.discount.room;

import com.fasterxml.jackson.databind.JsonNode;
import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.EnvelopeCodec.InvalidEnvelopeException;
import com.roomscanner.pp.messaging.MessageEnvelope;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Reads {@code room.upserted} events on {@code pp.room.events} and keeps {@link RoomOwners} up to date (#106), also
 * whether the room is archived (#201).
 * Its own consumer group reads from the earliest offset, so rooms published before Discount started are known too.
 * Other event types are skipped. A message that is not a valid envelope or lacks a field is logged and dropped, so
 * one bad message cannot block the partition. A failure while applying the event that {@link DatabaseOutage} sees as
 * an outage is rethrown as {@link RoomEventOutage}, which {@link RoomEventErrorHandling} retries without a limit;
 * anything else is skipped there.
 */
@Component
@ConditionalOnProperty(name = "discount.room-events.enabled", havingValue = "true", matchIfMissing = true)
class RoomOwnerListener {

    private static final Logger log = LoggerFactory.getLogger(RoomOwnerListener.class);

    private final RoomOwners owners;
    private final EnvelopeCodec codec;

    RoomOwnerListener(RoomOwners owners, EnvelopeCodec codec) {
        this.owners = owners;
        this.codec = codec;
    }

    @KafkaListener(topics = "${discount.room-events.topic}", groupId = "${discount.room-events.group}",
            properties = "auto.offset.reset=earliest")
    void onMessage(String message) {
        RoomOwnerEvent event;
        try {
            MessageEnvelope<JsonNode> envelope = codec.decode(message);
            if (!RoomOwnerEvent.TYPE.equals(envelope.type())) {
                return;
            }
            event = codec.convert(envelope.payload(), RoomOwnerEvent.class);
        } catch (InvalidEnvelopeException e) {
            log.warn("Dropped a message on pp.room.events: {}", e.getMessage());
            return;
        }
        try {
            owners.apply(event.roomId(), event.providerId(), event.sourceVersion(), event.active());
        } catch (RuntimeException failure) {
            if (DatabaseOutage.isOutage(failure)) {
                throw new RoomEventOutage(failure);
            }
            throw failure;
        }
    }
}
