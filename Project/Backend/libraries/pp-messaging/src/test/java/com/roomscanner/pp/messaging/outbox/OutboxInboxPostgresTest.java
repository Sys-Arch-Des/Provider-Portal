package com.roomscanner.pp.messaging.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.MessageEnvelope;
import com.roomscanner.pp.messaging.inbox.InboxDeduplicator;
import com.roomscanner.pp.messaging.outbox.OutboxPostgresSupport.Database;
import com.roomscanner.pp.messaging.schema.MessagingSchema;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** The library's tables, writer and inbox on a real Postgres 17, including a service with two shards. */
@Testcontainers
class OutboxInboxPostgresTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = OutboxPostgresSupport.container();

    private final EnvelopeCodec codec = new EnvelopeCodec();

    // ---- schema ----

    @Test
    void theSchemaIsCreatedWithItsOwnHistoryTableAndCanRunAgain() {
        Database database = OutboxPostgresSupport.newDatabase(POSTGRES);

        MessagingSchema.migrate(database.dataSource());
        MessagingSchema.migrate(database.dataSource()); // every start runs it

        assertThat(database.count("outbox_event")).isZero();
        assertThat(database.count("inbox_message")).isZero();
        assertThat(database.jdbc().queryForList("SELECT version FROM flyway_schema_history_pp_messaging WHERE success ORDER BY installed_rank", String.class))
                .contains("1");
    }

    @Test
    void aDatabaseThatAlreadyHasTablesAndItsOwnMigrationsIsAccepted() {
        Database database = OutboxPostgresSupport.newDatabase(POSTGRES);
        database.jdbc().execute("CREATE TABLE room (id uuid PRIMARY KEY)");
        database.jdbc().execute("CREATE TABLE flyway_schema_history (installed_rank int)"); // the service's own history

        MessagingSchema.migrate(database.dataSource());

        assertThat(database.count("outbox_event")).isZero();
    }

    // ---- outbox writer ----

    @Test
    void aCommittedEventIsStoredWholeWithItsKey() {
        Database database = OutboxPostgresSupport.migratedDatabase(POSTGRES);
        OutboxWriter writer = new OutboxWriter(database.jdbc(), codec);

        MessageEnvelope<Map<String, String>> event = database.transaction().execute(status ->
                writer.enqueueEvent("pp.room.events", "room-1", "room.upserted", Map.of("roomId", "room-1")));

        Map<String, Object> row = database.jdbc().queryForMap(
                "SELECT event_id::text AS id, aggregate_id, topic, event_type, payload::text AS payload, published_at, publish_attempts FROM outbox_event");
        assertThat(row.get("id")).isEqualTo(event.messageId());
        assertThat(row.get("aggregate_id")).isEqualTo("room-1");
        assertThat(row.get("topic")).isEqualTo("pp.room.events");
        assertThat(row.get("event_type")).isEqualTo("room.upserted");
        assertThat(row.get("published_at")).isNull();
        assertThat(row.get("publish_attempts")).isEqualTo(0);
        // the stored envelope keeps the correlationId that every event carries
        MessageEnvelope<JsonNode> stored = codec.decode((String) row.get("payload"));
        assertThat(stored.messageId()).isEqualTo(event.messageId());
        assertThat(stored.correlationId()).isEqualTo(event.correlationId()).isNotBlank();
        assertThat(stored.payload().get("roomId").asText()).isEqualTo("room-1");
    }

    @Test
    void aRolledBackChangeLeavesNoEvent() {
        Database database = OutboxPostgresSupport.migratedDatabase(POSTGRES);
        OutboxWriter writer = new OutboxWriter(database.jdbc(), codec);

        assertThatThrownBy(() -> database.transaction().executeWithoutResult(status -> {
            writer.enqueueEvent("pp.room.events", "room-1", "room.upserted", Map.of());
            throw new IllegalStateException("the room insert failed");
        })).hasMessage("the room insert failed");

        assertThat(database.count("outbox_event")).isZero();
    }

    @Test
    void writingOutsideATransactionIsRefused() {
        Database database = OutboxPostgresSupport.migratedDatabase(POSTGRES);
        OutboxWriter writer = new OutboxWriter(database.jdbc(), codec);

        assertThatThrownBy(() -> writer.enqueueEvent("pp.room.events", "room-1", "room.upserted", Map.of()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("transaction");
        assertThat(database.count("outbox_event")).isZero();
    }

    @Test
    void anEventWithoutAKeyIsAllowed() {
        Database database = OutboxPostgresSupport.migratedDatabase(POSTGRES);
        OutboxWriter writer = new OutboxWriter(database.jdbc(), codec);

        database.transaction().executeWithoutResult(status -> writer.enqueueEvent("pp.room.events", null, "room.upserted", Map.of()));

        assertThat(database.jdbc().queryForObject("SELECT aggregate_id FROM outbox_event", String.class)).isNull();
    }

    @Test
    void theSameMessageCannotBeQueuedTwice() {
        Database database = OutboxPostgresSupport.migratedDatabase(POSTGRES);
        OutboxWriter writer = new OutboxWriter(database.jdbc(), codec);
        MessageEnvelope<Map<String, String>> event = MessageEnvelope.event("room.upserted", Map.of());
        database.transaction().executeWithoutResult(status -> writer.enqueue("pp.room.events", "k", event));

        assertThatThrownBy(() -> database.transaction().executeWithoutResult(status -> writer.enqueue("pp.room.events", "k", event)))
                .hasMessageContaining("outbox_event_pkey");
    }

    // ---- two shards ----

    @Test
    void eachShardKeepsItsOwnEventsAndTheTransactionOfAnotherShardDoesNotCount() {
        Database vn = OutboxPostgresSupport.migratedDatabase(POSTGRES);
        Database us = OutboxPostgresSupport.migratedDatabase(POSTGRES);
        OutboxWriter vnWriter = new OutboxWriter(vn.jdbc(), codec);
        OutboxWriter usWriter = new OutboxWriter(us.jdbc(), codec);

        vn.transaction().executeWithoutResult(status -> vnWriter.enqueueEvent("pp.room.events", "room-vn", "room.upserted", Map.of()));
        us.transaction().executeWithoutResult(status -> usWriter.enqueueEvent("pp.room.events", "room-us", "room.upserted", Map.of()));

        assertThat(vn.jdbc().queryForObject("SELECT aggregate_id FROM outbox_event", String.class)).isEqualTo("room-vn");
        assertThat(us.jdbc().queryForObject("SELECT aggregate_id FROM outbox_event", String.class)).isEqualTo("room-us");
        // a writer for shard US inside a transaction on shard VN is a bug: refused, not written to the wrong shard
        assertThatThrownBy(() -> vn.transaction().executeWithoutResult(status ->
                usWriter.enqueueEvent("pp.room.events", "room-x", "room.upserted", Map.of())))
                .isInstanceOf(IllegalStateException.class);
        assertThat(us.count("outbox_event")).isEqualTo(1);
    }

    // ---- inbox ----

    @Test
    void aDuplicateMessageIsSkippedAndTheHandlerRunsOnce() {
        Database database = OutboxPostgresSupport.migratedDatabase(POSTGRES);
        InboxDeduplicator inbox = new InboxDeduplicator(database.jdbc(), database.transaction());
        MessageEnvelope<Map<String, String>> message = MessageEnvelope.event("room.upserted", Map.of());
        AtomicInteger runs = new AtomicInteger();

        boolean first = inbox.processOnce("search-service", message, runs::incrementAndGet);
        boolean second = inbox.processOnce("search-service", message, runs::incrementAndGet);

        assertThat(first).isTrue();
        assertThat(second).isFalse();
        assertThat(runs).hasValue(1);
        assertThat(database.count("inbox_message")).isEqualTo(1);
    }

    @Test
    void anotherConsumerHandlesTheSameMessageAgain() {
        Database database = OutboxPostgresSupport.migratedDatabase(POSTGRES);
        InboxDeduplicator inbox = new InboxDeduplicator(database.jdbc(), database.transaction());
        MessageEnvelope<Map<String, String>> message = MessageEnvelope.event("room.upserted", Map.of());
        AtomicInteger runs = new AtomicInteger();

        inbox.processOnce("search-service", message, runs::incrementAndGet);
        inbox.processOnce("booking-service", message, runs::incrementAndGet);

        assertThat(runs).hasValue(2);
    }

    @Test
    void aFailedHandlerLeavesNoClaimSoTheRedeliveryRunsAgain() {
        Database database = OutboxPostgresSupport.migratedDatabase(POSTGRES);
        InboxDeduplicator inbox = new InboxDeduplicator(database.jdbc(), database.transaction());
        MessageEnvelope<Map<String, String>> message = MessageEnvelope.event("room.upserted", Map.of());

        assertThatThrownBy(() -> inbox.processOnce("search-service", message, () -> {
            throw new IllegalStateException("projection failed");
        })).hasMessage("projection failed");
        assertThat(database.count("inbox_message")).isZero();

        assertThat(inbox.processOnce("search-service", message, () -> { })).isTrue();
    }

    @Test
    void anOpaqueNonUuidMessageIdFromAnotherSystemIsAccepted() {
        Database database = OutboxPostgresSupport.migratedDatabase(POSTGRES);
        InboxDeduplicator inbox = new InboxDeduplicator(database.jdbc(), database.transaction());
        MessageEnvelope<Map<String, String>> fromCp = new MessageEnvelope<>("cp-msg-0001", "corr-1", "booking.outcome.changed",
                Instant.now(), null, Map.of());

        assertThat(inbox.processOnce("booking-service", fromCp, () -> { })).isTrue();
        assertThat(inbox.processOnce("booking-service", fromCp, () -> { })).isFalse();
    }
}
