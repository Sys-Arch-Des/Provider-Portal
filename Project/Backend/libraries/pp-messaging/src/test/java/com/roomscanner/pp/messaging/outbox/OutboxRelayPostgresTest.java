package com.roomscanner.pp.messaging.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.MessageEnvelope;
import com.roomscanner.pp.messaging.outbox.OutboxPostgresSupport.Database;
import com.roomscanner.pp.messaging.requestreply.EnvelopeSender;
import java.sql.Connection;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CopyOnWriteArraySet;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** The relay against a real Postgres 17 with a sender that can be told to fail or to hang. */
@Testcontainers
class OutboxRelayPostgresTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = OutboxPostgresSupport.container();

    private final EnvelopeCodec codec = new EnvelopeCodec();

    /** Records every send; keys in {@code failing} are refused, keys in {@code hanging} never complete. */
    private static final class FakeSender implements EnvelopeSender {

        final List<Sent> sent = new CopyOnWriteArrayList<>();
        final Set<String> failing = new CopyOnWriteArraySet<>();
        final Set<String> hanging = new CopyOnWriteArraySet<>();

        @Override
        public CompletableFuture<Void> send(String topic, String key, String json) {
            sent.add(new Sent(topic, key, json));
            if (failing.contains(key)) {
                return CompletableFuture.failedFuture(new IllegalStateException("broker refused " + key));
            }
            return hanging.contains(key) ? new CompletableFuture<>() : CompletableFuture.completedFuture(null);
        }

        List<String> keys() {
            return sent.stream().map(Sent::key).toList();
        }
    }

    private record Sent(String topic, String key, String json) {
    }

    private OutboxRelay relay(Database database, FakeSender sender) {
        return new OutboxRelay(database.jdbc(), database.transaction(), sender, 100, Duration.ofSeconds(5));
    }

    private MessageEnvelope<Map<String, String>> enqueue(Database database, String key) {
        OutboxWriter writer = new OutboxWriter(database.jdbc(), codec);
        return database.transaction().execute(status -> writer.enqueueEvent("pp.room.events", key, "room.upserted", Map.of("id", key)));
    }

    @Test
    void aCommittedEventIsPublishedOnceWithItsOriginalEnvelope() {
        Database database = OutboxPostgresSupport.migratedDatabase(POSTGRES);
        FakeSender sender = new FakeSender();
        MessageEnvelope<Map<String, String>> event = enqueue(database, "room-1");

        int sent = relay(database, sender).publishPending();
        int again = relay(database, sender).publishPending();

        assertThat(sent).isEqualTo(1);
        assertThat(again).isZero();
        assertThat(sender.sent).hasSize(1);
        Sent published = sender.sent.get(0);
        assertThat(published.topic()).isEqualTo("pp.room.events");
        assertThat(published.key()).isEqualTo("room-1");
        MessageEnvelope<JsonNode> envelope = codec.decode(published.json());
        assertThat(envelope.messageId()).isEqualTo(event.messageId());
        assertThat(envelope.correlationId()).isEqualTo(event.correlationId());
        Map<String, Object> row = database.jdbc().queryForMap("SELECT published_at, publish_attempts, last_error FROM outbox_event");
        assertThat(row.get("published_at")).isNotNull();
        assertThat(row.get("publish_attempts")).isEqualTo(1);
        assertThat(row.get("last_error")).isNull();
    }

    @Test
    void aRefusedEventKeepsItsErrorWaitsAndThenGoesOutWithTheSameMessageId() {
        Database database = OutboxPostgresSupport.migratedDatabase(POSTGRES);
        FakeSender sender = new FakeSender();
        sender.failing.add("room-1");
        MessageEnvelope<Map<String, String>> event = enqueue(database, "room-1");

        relay(database, sender).publishPending();

        Map<String, Object> row = database.jdbc().queryForMap(
                "SELECT published_at, publish_attempts, last_error, next_attempt_at > now() AS waits FROM outbox_event");
        assertThat(row.get("published_at")).isNull();
        assertThat(row.get("publish_attempts")).isEqualTo(1);
        assertThat((String) row.get("last_error")).contains("broker refused room-1");
        assertThat(row.get("waits")).isEqualTo(true);
        assertThat(relay(database, sender).publishPending()).as("not due yet, nothing is sent").isZero();

        sender.failing.clear();
        database.jdbc().update("UPDATE outbox_event SET next_attempt_at = now()");
        assertThat(relay(database, sender).publishPending()).isEqualTo(1);

        assertThat(database.jdbc().queryForObject("SELECT publish_attempts FROM outbox_event", Integer.class)).isEqualTo(2);
        assertThat(database.jdbc().queryForObject("SELECT last_error IS NULL FROM outbox_event", Boolean.class)).isTrue();
        assertThat(codec.decode(sender.sent.get(1).json()).messageId()).isEqualTo(event.messageId());
    }

    @Test
    void theDelayDoublesWithEveryFailureUpToFiveMinutes() {
        Database database = OutboxPostgresSupport.migratedDatabase(POSTGRES);
        FakeSender sender = new FakeSender();
        sender.failing.add("room-1");
        enqueue(database, "room-1");
        OutboxRelay relay = relay(database, sender);

        List<Long> delays = new CopyOnWriteArrayList<>();
        for (int attempt = 0; attempt < 12; attempt++) {
            database.jdbc().update("UPDATE outbox_event SET next_attempt_at = now()");
            relay.publishPending();
            delays.add(database.jdbc().queryForObject("SELECT round(extract(epoch FROM next_attempt_at - now()))::bigint FROM outbox_event", Long.class));
        }

        assertThat(delays).containsExactly(1L, 2L, 4L, 8L, 16L, 32L, 64L, 128L, 256L, 300L, 300L, 300L);
    }

    @Test
    void aFailedEventHoldsBackLaterEventsOfItsOwnKeyButNotOfOtherKeys() {
        Database database = OutboxPostgresSupport.migratedDatabase(POSTGRES);
        FakeSender sender = new FakeSender();
        sender.failing.add("room-1");
        enqueue(database, "room-1");
        enqueue(database, "room-2");
        enqueue(database, "room-1"); // a later change of room-1

        relay(database, sender).publishPending();
        relay(database, sender).publishPending();

        assertThat(sender.keys()).as("room-1 first row failed, its second row must wait, room-2 goes out")
                .containsExactly("room-1", "room-2");
        assertThat(database.jdbc().queryForObject("SELECT count(*) FROM outbox_event WHERE published_at IS NULL", Integer.class)).isEqualTo(2);
    }

    @Test
    void eventsOfOneKeyGoOutInTheOrderTheyWereWritten() {
        Database database = OutboxPostgresSupport.migratedDatabase(POSTGRES);
        FakeSender sender = new FakeSender();
        MessageEnvelope<Map<String, String>> first = enqueue(database, "room-1");
        MessageEnvelope<Map<String, String>> second = enqueue(database, "room-1");
        OutboxRelayScheduler scheduler = new OutboxRelayScheduler(List.of(relay(database, sender)), Duration.ofSeconds(1));

        scheduler.runOnce(); // one run sends one row per key, so the scheduler runs again until nothing is left

        assertThat(sender.sent.stream().map(s -> codec.decode(s.json()).messageId()).toList())
                .containsExactly(first.messageId(), second.messageId());
    }

    @Test
    void anEventWithoutAKeyIsNeverHeldBackByAnother() {
        Database database = OutboxPostgresSupport.migratedDatabase(POSTGRES);
        FakeSender sender = new FakeSender();
        OutboxWriter writer = new OutboxWriter(database.jdbc(), codec);
        database.transaction().executeWithoutResult(status -> {
            writer.enqueueEvent("pp.room.events", null, "room.upserted", Map.of());
            writer.enqueueEvent("pp.room.events", null, "room.upserted", Map.of());
        });

        assertThat(relay(database, sender).publishPending()).isEqualTo(2);
    }

    @Test
    void anEventTheBrokerNeverAcknowledgesIsMarkedFailedAfterTheTimeout() {
        Database database = OutboxPostgresSupport.migratedDatabase(POSTGRES);
        FakeSender sender = new FakeSender();
        sender.hanging.add("room-1");
        enqueue(database, "room-1");

        new OutboxRelay(database.jdbc(), database.transaction(), sender, 100, Duration.ofMillis(300)).publishPending();

        assertThat(database.jdbc().queryForObject("SELECT last_error FROM outbox_event", String.class)).contains("no acknowledgement");
        assertThat(database.jdbc().queryForObject("SELECT published_at IS NULL FROM outbox_event", Boolean.class)).isTrue();
    }

    @Test
    void whileAnotherInstanceIsPublishingThisDatabaseNothingIsSent() throws Exception {
        Database database = OutboxPostgresSupport.migratedDatabase(POSTGRES);
        FakeSender sender = new FakeSender();
        enqueue(database, "room-1");

        try (Connection other = database.dataSource().getConnection()) {
            other.setAutoCommit(false);
            try (var statement = other.createStatement()) {
                statement.execute("SELECT pg_advisory_xact_lock(hashtext('pp_messaging_outbox_relay'))");
            }
            assertThat(relay(database, sender).publishPending()).isZero();
            assertThat(sender.sent).isEmpty();
            other.rollback(); // releases the lock
        }

        assertThat(relay(database, sender).publishPending()).isEqualTo(1);
    }

    @Test
    void aBatchIsLimited() {
        Database database = OutboxPostgresSupport.migratedDatabase(POSTGRES);
        FakeSender sender = new FakeSender();
        enqueue(database, "a");
        enqueue(database, "b");
        enqueue(database, "c");

        int sent = new OutboxRelay(database.jdbc(), database.transaction(), sender, 2, Duration.ofSeconds(5)).publishPending();

        assertThat(sent).isEqualTo(2);
        assertThat(sender.keys()).containsExactly("a", "b");
    }

    // ---- two shards ----

    @Test
    void eachShardPublishesOnlyItsOwnEvents() {
        Database vn = OutboxPostgresSupport.migratedDatabase(POSTGRES);
        Database us = OutboxPostgresSupport.migratedDatabase(POSTGRES);
        enqueue(vn, "room-vn");
        enqueue(us, "room-us");
        FakeSender sender = new FakeSender();

        assertThat(relay(vn, sender).publishPending()).isEqualTo(1);
        assertThat(sender.keys()).containsExactly("room-vn");
        assertThat(us.jdbc().queryForObject("SELECT count(*) FROM outbox_event WHERE published_at IS NULL", Integer.class)).isEqualTo(1);

        new OutboxRelayScheduler(List.of(relay(vn, sender), relay(us, sender)), Duration.ofSeconds(1)).runOnce();
        assertThat(sender.keys()).containsExactly("room-vn", "room-us");
    }

    @Test
    void aShardThatCannotBeReachedDoesNotStopTheOtherShard() {
        Database broken = OutboxPostgresSupport.newDatabase(POSTGRES); // no outbox table: every run throws
        Database healthy = OutboxPostgresSupport.migratedDatabase(POSTGRES);
        enqueue(healthy, "room-us");
        FakeSender sender = new FakeSender();

        new OutboxRelayScheduler(List.of(relay(broken, sender), relay(healthy, sender)), Duration.ofSeconds(1)).runOnce();

        assertThat(sender.keys()).containsExactly("room-us");
    }
}
