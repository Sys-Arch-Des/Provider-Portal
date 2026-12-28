package com.roomscanner.pp.room.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;

import com.fasterxml.jackson.databind.JsonNode;
import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.MessageEnvelope;
import com.roomscanner.pp.messaging.outbox.OutboxRelay;
import com.roomscanner.pp.messaging.outbox.OutboxRelayScheduler;
import com.roomscanner.pp.room.RoomServiceTestSupport;
import com.roomscanner.pp.room.shard.RoomDatabases;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/** Room and branch changes reach {@code pp.room.events} through the outbox. */
class RoomEventsTest extends RoomServiceTestSupport {

    @Autowired
    private OutboxRelayScheduler relays;

    @Autowired
    private EnvelopeCodec codec;

    @MockitoSpyBean
    private RoomEventOutbox outbox;

    @Autowired
    private RoomDatabases databases;

    @Test
    void theOutboxRowIsWrittenInTheSameTransactionAsTheRoom() {
        String room = createRoom(createBranch(alice, "hcmc"));

        // xmin is the PostgreSQL transaction that inserted a row.
        assertThat(shard("VN").queryForObject("""
                SELECT r.xmin = o.xmin FROM room r JOIN outbox_event o ON o.aggregate_id = r.room_id::text
                WHERE r.room_id = ?""", Boolean.class, UUID.fromString(room))).isTrue();
        assertThat(count("US", "outbox_event")).isZero();
    }

    @Test
    void noRoomIsSavedWhenItsEventCantBeSaved() {
        String branch = createBranch(alice, "hcmc");
        doThrow(new IllegalStateException("outbox is broken")).when(outbox).roomUpserted(any(), any(), any());

        assertThat(post(alice, "/api/v1/branches/" + branch + "/rooms", room()).getStatusCode())
                .isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);

        assertThat(count("VN", "room")).isZero();
        assertThat(unpublished("VN")).isEqualTo(1); // the branch's own event
    }

    @Test
    void theRelayPublishesFullSnapshotsFromBothShardsOnce() {
        String branch = createBranch(alice, "hcmc");
        String room = createRoom(branch);
        String usBranch = createBranch(alice, "new-york");
        String roomMessageId = shard("VN").queryForObject(
                "SELECT event_id FROM outbox_event WHERE event_type = 'room.upserted'", String.class);

        relays.runOnce();
        relays.runOnce(); // nothing is left to send

        assertThat(unpublished("VN") + unpublished("US")).isZero();
        List<ConsumerRecord<String, String>> records = recordsFor(List.of(branch, room, usBranch));
        assertThat(records).extracting(ConsumerRecord::key).containsExactlyInAnyOrder(branch, room, usBranch);

        // Decoding as a consumer does also checks the timestamp and the correlationId (deviation D-1).
        MessageEnvelope<JsonNode> message = codec.decode(
                records.stream().filter(r -> r.key().equals(room)).findFirst().orElseThrow().value());
        assertThat(message.messageId()).isEqualTo(roomMessageId);
        assertThat(message.type()).isEqualTo("room.upserted");
        assertThat(message.attempt()).isNull(); // only requests and replies have one
        JsonNode payload = message.payload();
        assertThat(payload.get("sourceVersion").asLong()).isEqualTo(1);
        assertThat(payload.get("roomId").asText()).isEqualTo(room);
        assertThat(payload.get("branchId").asText()).isEqualTo(branch);
        assertThat(payload.get("providerId").asText()).isEqualTo(alice.toString());
        assertThat(payload.get("countryCode").asText()).isEqualTo("VN");
        assertThat(payload.get("cityCode").asText()).isEqualTo("hcmc");
        assertThat(payload.get("timezone").asText()).isEqualTo("Asia/Ho_Chi_Minh");
        assertThat(payload.get("status").asText()).isEqualTo("ACTIVE");
        assertThat(payload.get("capacity").asInt()).isEqualTo(2);
        assertThat(payload.get("quantity").asInt()).isEqualTo(5);
        assertThat(payload.at("/pricePerNight/amount").asLong()).isEqualTo(1_200_000);
        assertThat(payload.at("/pricePerNight/currency").asText()).isEqualTo("VND");
        assertThat(payload.get("amenities")).hasSize(2);
    }

    @Test
    void anUpdateIsPublishedAsTheNextVersionFromTheSameTransaction() {
        String room = createRoom(createBranch(alice, "hcmc"));

        assertThat(put(alice, "/api/v1/rooms/" + room, "1", update()).getStatusCode()).isEqualTo(HttpStatus.OK);

        // The room row was last written by the transaction that inserted the newest event.
        assertThat(shard("VN").queryForObject("""
                SELECT r.xmin = o.xmin FROM room r JOIN outbox_event o ON o.aggregate_id = r.room_id::text
                WHERE r.room_id = ? ORDER BY o.created_at DESC LIMIT 1""", Boolean.class, UUID.fromString(room))).isTrue();

        relays.runOnce();
        List<JsonNode> versions = recordsFor(List.of(room, room)).stream()
                .<JsonNode>map(r -> codec.decode(r.value()).payload()).toList();
        assertThat(versions).extracting(v -> v.get("sourceVersion").asLong()).containsExactly(1L, 2L);
        JsonNode payload = versions.getLast();
        assertThat(payload.get("name").asText()).isEqualTo("Garden Twin");
        assertThat(payload.get("quantity").asInt()).isEqualTo(1);
        assertThat(payload.at("/pricePerNight/amount").asLong()).isEqualTo(990_000);
        assertThat(payload.get("bookable").asBoolean()).isFalse();
        assertThat(payload.get("amenities")).extracting(JsonNode::asText).containsExactly("PETS_ALLOWED");
    }

    @Test
    void anUpdateIsNotSavedWhenItsEventCantBeSaved() {
        String room = createRoom(createBranch(alice, "hcmc"));
        JsonNode before = get(alice, "/api/v1/rooms/" + room).getBody();
        doThrow(new IllegalStateException("outbox is broken")).when(outbox).roomUpserted(any(), any(), any());

        assertThat(put(alice, "/api/v1/rooms/" + room, "1", update()).getStatusCode())
                .isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);

        assertThat(get(alice, "/api/v1/rooms/" + room).getBody()).isEqualTo(before);
    }

    @Test
    void aRoomInVietTriIsPublishedWithItsCity() {
        String room = createRoom(createBranch(alice, "viet-tri"));

        relays.runOnce();

        MessageEnvelope<JsonNode> message = codec.decode(recordsFor(List.of(room)).getFirst().value());
        assertThat(message.type()).isEqualTo("room.upserted");
        assertThat(message.payload().get("cityCode").asText()).isEqualTo("viet-tri");
        assertThat(message.payload().get("countryCode").asText()).isEqualTo("VN");
        assertThat(message.payload().get("timezone").asText()).isEqualTo("Asia/Ho_Chi_Minh");
        assertThat(message.payload().at("/pricePerNight/currency").asText()).isEqualTo("VND");
    }

    @Test
    void eventsStayInTheOutboxWhileKafkaIsDown() {
        createRoom(createBranch(alice, "hcmc"));
        OutboxRelayScheduler brokenKafka = new OutboxRelayScheduler(databases.shards().values().stream()
                .map(shard -> new OutboxRelay(new JdbcTemplate(shard),
                        new TransactionTemplate(new DataSourceTransactionManager(shard)),
                        (topic, key, message) -> CompletableFuture.failedFuture(new IllegalStateException("broker is down")),
                        100, Duration.ofSeconds(5)))
                .toList(), Duration.ofHours(1));

        brokenKafka.runOnce();
        assertThat(unpublished("VN")).isEqualTo(2);

        // A refused row waits 1 s before its next try; make it due now instead of sleeping.
        shard("VN").update("UPDATE outbox_event SET next_attempt_at = now()");
        relays.runOnce();
        assertThat(unpublished("VN")).isZero();
    }

    private static Map<String, Object> update() {
        Map<String, Object> body = room();
        body.putAll(Map.of("name", "Garden Twin", "quantity", 1, "pricePerNightMinor", 990_000, "bookable", false,
                "amenities", List.of("PETS_ALLOWED")));
        return body;
    }

    private String createRoom(String branch) {
        return post(alice, "/api/v1/branches/" + branch + "/rooms", room()).getBody().get("roomId").asText();
    }

    private int unpublished(String country) {
        return count(country, "outbox_event WHERE published_at IS NULL");
    }

    /** Reads the whole topic and keeps the records with these keys; other tests publish to it too. */
    private static List<ConsumerRecord<String, String>> recordsFor(List<String> keys) {
        Map<String, Object> config = Map.of("bootstrap.servers", KAFKA.getBootstrapServers(),
                "group.id", UUID.randomUUID().toString(), "auto.offset.reset", "earliest");
        List<ConsumerRecord<String, String>> found = new ArrayList<>();
        try (var consumer = new KafkaConsumer<>(config, new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(List.of("pp.room.events"));
            long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
            int quietPolls = 0;
            while (System.nanoTime() < deadline && (found.size() < keys.size() || quietPolls < 2)) {
                int before = found.size();
                consumer.poll(Duration.ofMillis(500)).forEach(r -> {
                    if (keys.contains(r.key())) {
                        found.add(r);
                    }
                });
                quietPolls = found.size() == before ? quietPolls + 1 : 0;
            }
        }
        return found;
    }
}
