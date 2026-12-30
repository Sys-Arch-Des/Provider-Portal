package com.roomscanner.pp.messaging.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.MessageEnvelope;
import com.roomscanner.pp.messaging.outbox.OutboxPostgresSupport.Database;
import com.roomscanner.pp.messaging.requestreply.EnvelopeSender;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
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

    private OutboxRelay relay(Database database, EnvelopeSender sender) {
        return relay(database, sender, 100, Duration.ofSeconds(5));
    }

    private OutboxRelay relay(Database database, EnvelopeSender sender, int batchSize, Duration sendTimeout) {
        return new OutboxRelay(database.jdbc(), database.transaction(), sender, batchSize, sendTimeout);
    }

    private static Integer countRows(Database database, String condition) {
        return database.jdbc().queryForObject("SELECT count(*) FROM outbox_event WHERE " + condition, Integer.class);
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

        List<Long> delays = new ArrayList<>();
        for (int attempt = 0; attempt < 12; attempt++) {
            database.jdbc().update("UPDATE outbox_event SET next_attempt_at = now()");
            relay.publishPending();
            delays.add(database.jdbc().queryForObject("SELECT round(extract(epoch FROM next_attempt_at - now()))::bigint FROM outbox_event", Long.class));
        }

        assertThat(delays).containsExactly(1L, 2L, 4L, 8L, 16L, 32L, 64L, 128L, 256L, 300L, 300L, 300L);
    }

    /** The Account Service drops a waiting event when a provider moves to another country (M2-67). */
    @Test
    void anEventDeletedWhileItIsSentAndRefusedDoesNotUndoTheRestOfTheRun() {
        Database database = OutboxPostgresSupport.migratedDatabase(POSTGRES);
        enqueue(database, "room-1");
        enqueue(database, "room-2");
        List<String> sent = new ArrayList<>();
        EnvelopeSender sender = (topic, key, json) -> {
            sent.add(key);
            if (!key.equals("room-2")) {
                return CompletableFuture.completedFuture(null);
            }
            // On another thread, so on a connection and a transaction of its own.
            CompletableFuture.runAsync(() ->
                    database.jdbc().update("DELETE FROM outbox_event WHERE aggregate_id = 'room-2'")).join();
            return CompletableFuture.failedFuture(new IllegalStateException("broker refused room-2"));
        };

        assertThat(relay(database, sender).publishPending()).isEqualTo(1);
        assertThat(relay(database, sender).publishPending()).isZero();

        assertThat(sent).containsExactly("room-1", "room-2");
        assertThat(countRows(database, "published_at IS NOT NULL")).isEqualTo(1);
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
        assertThat(countRows(database, "published_at IS NULL")).isEqualTo(2);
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

        relay(database, sender, 100, Duration.ofMillis(300)).publishPending();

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
            try (Statement statement = other.createStatement()) {
                statement.execute("SELECT pg_advisory_xact_lock(hashtext('pp_messaging_outbox_relay'))");
            }
            assertThat(relay(database, sender).publishPending()).isZero();
            assertThat(sender.sent).isEmpty();
            other.rollback(); // releases the lock
        }

        assertThat(relay(database, sender).publishPending()).isEqualTo(1);
    }

    @Test
    void aKeylessEventDoesNotCompeteWithAnOpaqueKeyThatLooksLikeItsSequence() {
        Database database = OutboxPostgresSupport.migratedDatabase(POSTGRES);
        FakeSender sender = new FakeSender();
        OutboxWriter writer = new OutboxWriter(database.jdbc(), codec);
        database.transaction().executeWithoutResult(status ->
                writer.enqueueEvent("pp.room.events", null, "room.upserted", Map.of()));
        String key = database.jdbc().queryForObject("SELECT 'seq:' || seq FROM outbox_event", String.class);
        enqueue(database, key);

        assertThat(relay(database, sender).publishPending()).isEqualTo(2);
        assertThat(sender.keys()).containsExactly(null, key);
    }

    @Test
    void aDelayedKeyDoesNotFillTheBatchOrLetItsLaterEventsOvertakeIt() {
        Database database = OutboxPostgresSupport.migratedDatabase(POSTGRES);
        FakeSender sender = new FakeSender();
        enqueue(database, "held");
        database.jdbc().update("UPDATE outbox_event SET next_attempt_at = now() + interval '1 hour'");
        enqueue(database, "held");
        enqueue(database, "a");
        enqueue(database, "a");
        enqueue(database, "b");
        enqueue(database, "c");
        OutboxRelay relay = relay(database, sender, 2, Duration.ofSeconds(5));

        assertThat(relay.publishPending()).isEqualTo(2);
        assertThat(sender.keys()).containsExactly("a", "b");
        assertThat(relay.publishPending()).isEqualTo(2);
        assertThat(sender.keys()).containsExactly("a", "b", "a", "c");
        assertThat(relay.publishPending()).isZero();
        assertThat(countRows(database, "published_at IS NULL")).isEqualTo(2);
    }

    @Test
    void cleanupUsesPublicationTimeAndNeverDeletesUnpublishedFailures() {
        Database db = OutboxPostgresSupport.migratedDatabase(POSTGRES);
        OutboxRelay relay = relay(db, new FakeSender());
        enqueue(db, "recent");
        enqueue(db, "pending");
        enqueue(db, "failed");
        db.jdbc().update("UPDATE outbox_event SET created_at = now() - interval '60 days'");
        db.jdbc().update("UPDATE outbox_event SET published_at = now() WHERE aggregate_id = 'recent'");
        db.jdbc().update("UPDATE outbox_event SET publish_attempts = 100 WHERE aggregate_id = 'failed'");
        db.jdbc().update("""
                INSERT INTO outbox_event (event_id, topic, event_type, payload, published_at)
                SELECT gen_random_uuid(), 'test', 'test', '{}', now() - interval '31 days'
                FROM generate_series(1, 1001)
                """);

        assertThat(relay.deleteExpiredPublished(0)).isZero();
        assertThat(relay.deleteExpiredPublished(30)).isEqualTo(1000);
        assertThat(relay.deleteExpiredPublished(30)).isOne();
        assertThat(relay.deleteExpiredPublished(30)).isZero();
        assertThat(db.jdbc().queryForList("SELECT aggregate_id FROM outbox_event ORDER BY seq", String.class))
                .containsExactly("recent", "pending", "failed");
    }

    @Test
    void schedulerCleansEachShardWithoutWaitingForAPublish() throws InterruptedException {
        Database first = OutboxPostgresSupport.migratedDatabase(POSTGRES);
        Database second = OutboxPostgresSupport.migratedDatabase(POSTGRES);
        for (Database db : List.of(first, second)) {
            enqueue(db, "old");
            db.jdbc().update("UPDATE outbox_event SET published_at = now() - interval '8 days'");
        }
        FakeSender sender = new FakeSender();
        OutboxRelayScheduler scheduler = new OutboxRelayScheduler(
                List.of(relay(first, sender), relay(second, sender)), Duration.ofMinutes(5), 7);
        scheduler.start();
        try {
            long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
            while (second.count("outbox_event") != 0 && System.nanoTime() < deadline) {
                Thread.sleep(25);
            }
            assertThat(first.count("outbox_event")).isZero();
            assertThat(second.count("outbox_event")).isZero();
            assertThat(sender.sent).isEmpty();
        } finally {
            scheduler.stop();
        }
    }

    @Test
    void cleanupSkipsLockedEventsAndRevisitsThemAfterRelease() throws Exception {
        Database db = OutboxPostgresSupport.migratedDatabase(POSTGRES);
        OutboxRelay relay = relay(db, new FakeSender());
        enqueue(db, "locked");
        enqueue(db, "free");
        db.jdbc().update("UPDATE outbox_event SET published_at = now() - interval '8 days'");
        try (Connection connection = db.dataSource().getConnection(); Statement statement = connection.createStatement()) {
            connection.setAutoCommit(false);
            statement.execute("SELECT seq FROM outbox_event WHERE aggregate_id = 'locked' FOR UPDATE");
            assertThat(relay.deleteExpiredPublished(7)).isOne();
            assertThat(countRows(db, "aggregate_id = 'locked'")).isOne();
            connection.rollback();
        }
        assertThat(relay.deleteExpiredPublished(7)).isOne();
    }

    @Test
    void aBatchIsLimited() {
        Database database = OutboxPostgresSupport.migratedDatabase(POSTGRES);
        FakeSender sender = new FakeSender();
        enqueue(database, "a");
        enqueue(database, "b");
        enqueue(database, "c");

        int sent = relay(database, sender, 2, Duration.ofSeconds(5)).publishPending();

        assertThat(sent).isEqualTo(2);
        assertThat(sender.keys()).containsExactly("a", "b");
    }

    // ---- bounds on a run (a slow or dead broker) ----

    @Test
    void aRunStopsStartingSendsOnceTheSendTimeoutHasPassedAndLeavesTheRestUntouched() {
        Database database = OutboxPostgresSupport.migratedDatabase(POSTGRES);
        for (int i = 0; i < 10; i++) {
            enqueue(database, "room-" + i);
        }
        List<String> started = new CopyOnWriteArrayList<>();
        EnvelopeSender blockingSend = (topic, key, json) -> { // the send call itself blocks, like max.block.ms
            started.add(key);
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return CompletableFuture.completedFuture(null);
        };

        long begin = System.nanoTime();
        int published = relay(database, blockingSend, 100, Duration.ofMillis(500)).publishPending();
        long tookMillis = Duration.ofNanos(System.nanoTime() - begin).toMillis();

        assertThat(started).as("about 500 ms / 200 ms sends, not all ten").hasSizeBetween(2, 4);
        assertThat(tookMillis).isLessThan(1500);
        assertThat(published).isEqualTo(started.size());
        assertThat(countRows(database, "published_at IS NULL AND publish_attempts = 0"))
                .as("rows that were never started keep zero attempts").isEqualTo(10 - started.size());
    }

    @Test
    void whenATopicFailsAtOnceItsOtherRowsAreSkippedForThisRunWithoutCountingAnAttempt() {
        Database database = OutboxPostgresSupport.migratedDatabase(POSTGRES);
        for (int i = 0; i < 5; i++) {
            enqueue(database, "room-" + i);
        }
        FakeSender sender = new FakeSender();
        sender.failing.addAll(Set.of("room-0", "room-1", "room-2", "room-3", "room-4")); // every send fails on return

        int published = relay(database, sender).publishPending();

        assertThat(published).isZero();
        assertThat(sender.sent).as("only the first row of the topic was tried").hasSize(1);
        assertThat(countRows(database, "publish_attempts = 0")).isEqualTo(4);
        assertThat(countRows(database, "publish_attempts = 1")).isEqualTo(1);
    }

    @Test
    void aBrokenBrokerEndsTheSchedulersLoopInsteadOfSpinning() {
        Database database = OutboxPostgresSupport.migratedDatabase(POSTGRES);
        enqueue(database, "room-1");
        FakeSender sender = new FakeSender();
        sender.failing.add("room-1");

        new OutboxRelayScheduler(List.of(relay(database, sender)), Duration.ofSeconds(1)).runOnce();

        assertThat(sender.sent).hasSize(1);
    }

    @Test
    void anInterruptedRunCountsNoFailedAttemptAndLeavesTheRowForTheNextRun() throws Exception {
        Database database = OutboxPostgresSupport.migratedDatabase(POSTGRES);
        FakeSender sender = new FakeSender();
        sender.hanging.add("room-1");
        enqueue(database, "room-1");
        OutboxRelay relay = new OutboxRelay(database.jdbc(), database.transaction(), sender, 100, Duration.ofSeconds(30));
        Thread run = new Thread(relay::publishPending);

        run.start();
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (sender.sent.isEmpty() && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        run.interrupt(); // the service is shutting down
        run.join(5000);

        assertThat(run.isAlive()).isFalse();
        assertThat(database.jdbc().queryForObject("SELECT publish_attempts FROM outbox_event", Integer.class)).isZero();
        assertThat(database.jdbc().queryForObject("SELECT published_at IS NULL AND last_error IS NULL FROM outbox_event", Boolean.class)).isTrue();
    }

    @Test
    void aStalledShardDoesNotDelayAnotherShardBecauseEachRelayHasItsOwnThread() throws Exception {
        Database stalled = OutboxPostgresSupport.migratedDatabase(POSTGRES);
        Database healthy = OutboxPostgresSupport.migratedDatabase(POSTGRES);
        enqueue(stalled, "room-a");
        enqueue(healthy, "room-b");
        CountDownLatch release = new CountDownLatch(1);
        EnvelopeSender blocksInSend = (topic, key, json) -> { // like a send waiting for metadata
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return CompletableFuture.completedFuture(null);
        };
        FakeSender healthySender = new FakeSender();
        OutboxRelayScheduler scheduler = new OutboxRelayScheduler(List.of(
                new OutboxRelay(stalled.jdbc(), stalled.transaction(), blocksInSend, 100, Duration.ofSeconds(30)),
                relay(healthy, healthySender)), Duration.ofMillis(50));

        try {
            scheduler.start();
            long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
            while (healthySender.sent.isEmpty() && System.nanoTime() < deadline) {
                Thread.sleep(20);
            }
            assertThat(healthySender.keys()).as("the other shard published while the first one is stuck").containsExactly("room-b");
        } finally {
            release.countDown();
            scheduler.stop();
        }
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
        assertThat(countRows(us, "published_at IS NULL")).isEqualTo(1);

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
