package com.roomscanner.pp.room.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.roomscanner.pp.room.RoomServiceTestSupport;
import com.roomscanner.pp.room.shard.Shards;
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
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/** Room and branch changes reach {@code pp.room.events} through the outbox. */
class RoomEventsTest extends RoomServiceTestSupport {

    @Autowired
    private OutboxRelay relay;

    @Autowired
    private ObjectMapper json;

    @MockitoSpyBean
    private RoomEventOutbox outbox;

    @Autowired
    private Shards shards;

    @Autowired
    private OutboxRepository events;

    @Test
    void theOutboxRowIsWrittenInTheSameTransactionAsTheRoom() {
        String room = createRoom(createBranch(alice, "hcmc"));

        // xmin is the PostgreSQL transaction that inserted a row.
        assertThat(shard("VN").queryForObject("""
                SELECT r.xmin = o.xmin FROM room r JOIN outbox_event o ON o.aggregate_id = r.room_id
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
    void theRelayPublishesFullSnapshotsFromBothShardsOnce() throws Exception {
        String branch = createBranch(alice, "hcmc");
        String room = createRoom(branch);
        String usBranch = createBranch(alice, "new-york");
        String roomMessageId = shard("VN").queryForObject(
                "SELECT event_id FROM outbox_event WHERE event_type = 'room.upserted'", String.class);

        relay.publishAll();
        relay.publishAll(); // nothing is left to send

        assertThat(unpublished("VN") + unpublished("US")).isZero();
        List<ConsumerRecord<String, String>> records = recordsFor(List.of(branch, room, usBranch));
        assertThat(records).extracting(ConsumerRecord::key).containsExactlyInAnyOrder(branch, room, usBranch);

        JsonNode message = json.readTree(records.stream().filter(r -> r.key().equals(room)).findFirst().get().value());
        assertThat(message.get("messageId").asText()).isEqualTo(roomMessageId);
        assertThat(message.get("type").asText()).isEqualTo("room.upserted");
        assertThat(message.get("timestamp").isTextual()).isTrue();
        JsonNode payload = message.get("payload");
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
    void eventsStayInTheOutboxWhileKafkaIsDown() {
        createRoom(createBranch(alice, "hcmc"));
        KafkaTemplate<String, String> brokenKafka = mock();
        when(brokenKafka.send(anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.failedFuture(new KafkaException("broker is down")));

        new OutboxRelay(shards, events, brokenKafka, json).publishAll();
        assertThat(unpublished("VN")).isEqualTo(2);

        relay.publishAll();
        assertThat(unpublished("VN")).isZero();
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
