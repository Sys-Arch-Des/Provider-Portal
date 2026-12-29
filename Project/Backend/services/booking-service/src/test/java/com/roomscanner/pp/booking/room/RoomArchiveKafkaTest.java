package com.roomscanner.pp.booking.room;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.roomscanner.pp.booking.BookingDatabasesTestSupport;
import com.roomscanner.pp.booking.shard.ShardRouter;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.testcontainers.kafka.KafkaContainer;

/** PP-BOOKING-CHECK over a real Kafka. The test plays the Room Service and writes the JSON by hand. */
class RoomArchiveKafkaTest extends BookingDatabasesTestSupport {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void answersTheRoomServiceByCorrelationId() {
        emptyAllTables();
        UUID room = UUID.randomUUID();
        new RoomSnapshotProjector(DATABASES_UNDER_TEST, new ShardRouter(DATABASES_UNDER_TEST)).apply(new RoomUpserted(room,
                UUID.randomUUID(), UUID.randomUUID(), "Double", "ACTIVE", true, null, null, 3, 2,
                new RoomUpserted.Money(6000L, "USD"), "UTC", 1L));
        try (var kafka = new KafkaContainer("apache/kafka:4.1.1")) {
            kafka.start();
            try (var producer = new KafkaProducer<>(Map.of("bootstrap.servers", kafka.getBootstrapServers()),
                            new StringSerializer(), new StringSerializer());
                    var replies = new KafkaConsumer<>(Map.of("bootstrap.servers", kafka.getBootstrapServers(),
                            "group.id", "test", "auto.offset.reset", "earliest", "metadata.max.age.ms", 500),
                            new StringDeserializer(), new StringDeserializer())) {
                for (String version : List.of("1", "2", "\"1\"")) {
                    producer.send(new ProducerRecord<>("pp.booking.check.request", room.toString(), """
                            {"messageId": "%s", "correlationId": "ask-%s", "type": "booking.check.request",
                             "timestamp": "2026-12-28T02:00:00Z", "attempt": 1,
                             "payload": {"roomId": "%s", "sourceVersion": %s}}
                            """.formatted(UUID.randomUUID(), version.replace("\"", "text-"), room, version)));
                }
                producer.flush();
                try (var service = startService(kafka.getBootstrapServers(), "--booking.room-check.enabled=true")) {
                    replies.subscribe(List.of("pp.booking.check.response"));
                    var answers = new HashMap<String, JsonNode>();
                    var keys = new ArrayList<String>();
                    await().atMost(Duration.ofSeconds(30)).pollInSameThread().until(() -> {
                        for (var record : replies.poll(Duration.ofMillis(200))) {
                            JsonNode envelope = JSON.readTree(record.value());
                            assertThat(envelope.path("type").asText()).isEqualTo("booking.check.response");
                            answers.put(envelope.path("correlationId").asText(), envelope.path("payload"));
                            keys.add(record.key());
                        }
                        return answers.size() == 3;
                    });

                    assertThat(answers.get("ask-1").path("data")).isEqualTo(JSON.readTree("""
                            {"roomId": "%s", "sourceVersion": 1, "closed": true, "activeBookings": 0, "activeHolds": 0}
                            """.formatted(room)));
                    assertThat(answers.get("ask-2").at("/error/code").asText()).isEqualTo("TEMPORARILY_UNAVAILABLE");
                    assertThat(answers.get("ask-2").at("/error/retryable").asBoolean()).isTrue();
                    assertThat(answers.get("ask-text-1text-").at("/error/code").asText()).isEqualTo("VALIDATION_ERROR");
                    assertThat(keys).containsOnly(room.toString());
                }
            } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
