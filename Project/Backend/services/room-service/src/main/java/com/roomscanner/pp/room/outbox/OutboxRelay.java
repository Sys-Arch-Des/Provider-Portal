package com.roomscanner.pp.room.outbox;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.roomscanner.pp.messaging.MessageEnvelope;
import com.roomscanner.pp.room.shard.Shards;
import java.time.Instant;
import java.util.concurrent.ExecutionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Publishes committed outbox events on Kafka in the {@code pp-messaging} envelope, oldest first.
 *
 * <p>Delivery is at least once: a crash between the send and the commit sends the event again with the same
 * {@code messageId}. When Kafka is down the events stay in the outbox and the next run tries again.
 */
@Component
class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

    private final Shards shards;
    private final OutboxRepository events;
    private final KafkaTemplate<String, String> kafka;
    private final ObjectMapper json;

    OutboxRelay(Shards shards, OutboxRepository events, KafkaTemplate<String, String> kafka, ObjectMapper json) {
        this.shards = shards;
        this.events = events;
        this.kafka = kafka;
        this.json = json;
    }

    @Scheduled(fixedDelayString = "${room.outbox.poll-interval}")
    void publishAll() {
        for (String country : shards.countries()) {
            try {
                shards.write(country, () -> publishPending(country));
            } catch (RuntimeException e) {
                log.error("Could not read the outbox of shard {}; trying again", country, e);
            }
        }
    }

    /** Returns how many events were published. Stops at the first failure, keeping what was already sent. */
    private int publishPending(String country) {
        if (!events.tryLockRelay()) {
            return 0;
        }
        int published = 0;
        for (OutboxEvent event : events.findTop100ByPublishedAtIsNullOrderByCreatedAt()) {
            try {
                send(event);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (ExecutionException | KafkaException | JsonProcessingException e) {
                log.warn("Could not publish event {} of shard {}; trying again: {}", event.getId(), country, e.toString());
                break;
            }
            event.markPublished(Instant.now());
            published++;
        }
        return published;
    }

    private void send(OutboxEvent event) throws JsonProcessingException, ExecutionException, InterruptedException {
        MessageEnvelope<JsonNode> message = new MessageEnvelope<>(event.getId().toString(), null, event.getEventType(),
                Instant.now(), null, json.readTree(event.getPayload()));
        // Bounded by the producer's delivery.timeout.ms.
        kafka.send(event.getTopic(), event.getAggregateId().toString(), json.writeValueAsString(message)).get();
    }
}
