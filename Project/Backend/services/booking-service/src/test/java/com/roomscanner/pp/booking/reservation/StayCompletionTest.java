package com.roomscanner.pp.booking.reservation;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.roomscanner.pp.booking.BookingDatabasesTestSupport;
import com.roomscanner.pp.booking.shard.ShardId;
import com.roomscanner.pp.booking.shard.ShardRouter;
import com.roomscanner.pp.messaging.EnvelopeCodec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** When and how a booking is completed after the stay, on real databases. Every stay here ends on 12 January 2027. */
class StayCompletionTest extends BookingDatabasesTestSupport {

    private static final String LONG_AFTER = "2027-01-20T00:00:00Z";

    private final JdbcTemplate shard = DATABASES_UNDER_TEST.shard(SHARD_2);

    @BeforeEach
    void noBookings() {
        emptyAllTables();
    }

    /** The day ends at midnight at the property, also where that is already the next or still the same day in UTC. */
    @ParameterizedTest
    @CsvSource({
            "Asia/Ho_Chi_Minh,    2027-01-12T16:59:59Z, APPROVED",
            "Asia/Ho_Chi_Minh,    2027-01-12T17:00:00Z, COMPLETED",
            "America/New_York,    2027-01-13T04:59:59Z, APPROVED",
            "America/New_York,    2027-01-13T05:00:00Z, COMPLETED",
            "America/Los_Angeles, 2027-01-13T07:59:59Z, APPROVED",
            "America/Los_Angeles, 2027-01-13T08:00:00Z, COMPLETED",
            "Pacific/Kiritimati,  2027-01-12T10:00:00Z, COMPLETED"})
    void aBookingIsCompletedWhenItsCheckOutDayIsOverAtTheProperty(String timeZone, String now, String status) {
        approved(SHARD_2);
        shard.update("UPDATE booking SET property_timezone = ?", timeZone);

        sweepAt(now);

        assertThat(statuses(shard)).containsExactly(status);
    }

    @Test
    void theHistoryAndTheMessageToCpAreStoredWithTheStatus() throws Exception {
        UUID booking = approved(SHARD_2);

        sweepAt(LONG_AFTER);
        sweepAt(LONG_AFTER);

        assertThat(shard.queryForMap("SELECT status, version FROM booking")).isEqualTo(Map.of("status", "COMPLETED", "version", 3));
        assertThat(shard.queryForMap("SELECT * FROM booking_status_history WHERE version = 3"))
                .containsEntry("change_kind", "STATUS").containsEntry("from_status", "APPROVED")
                .containsEntry("to_status", "COMPLETED").containsEntry("actor", "SYSTEM");
        assertThat(events(shard)).isEqualTo(1);
        JsonNode event = new ObjectMapper().readTree(shard.queryForObject("SELECT payload::text FROM outbox_event", String.class));
        assertThat(event.path("type").asText()).isEqualTo("booking.outcome.changed");
        assertThat(event.at("/payload/bookingId").asText()).isEqualTo(booking.toString());
        assertThat(event.at("/payload/status").asText()).isEqualTo("COMPLETED");
        assertThat(event.at("/payload/reservationVersion").asInt()).isEqualTo(3);
        assertThat(event.at("/payload/reviewEligibilityStatus").asText()).isEqualTo("ELIGIBLE");
    }

    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "CANCELLED_BY_CUSTOMER", "CANCELLED_BY_PROVIDER"})
    void aBookingThatWasNotApprovedStaysAsItIs(String status) {
        approved(SHARD_2);
        shard.update("UPDATE booking SET status = ?", status);

        sweepAt(LONG_AFTER);

        assertThat(shard.queryForMap("SELECT status, version FROM booking")).isEqualTo(Map.of("status", status, "version", 2));
        assertThat(events(shard)).isZero();
    }

    /** The first booking cannot store its history row, so its new status is undone too. The next one is still completed. */
    @Test
    void aBookingThatFailsIsUndoneAndDoesNotStopTheNextOne() {
        UUID broken = approved(SHARD_2);
        shard.update("UPDATE booking SET check_in = '2027-01-08', check_out = '2027-01-10'"); // it goes first
        shard.update("INSERT INTO booking_status_history (booking_id, version, change_kind, to_status, actor) "
                + "VALUES (?, 3, 'STATUS', 'APPROVED', 'SYSTEM')", broken);
        UUID next = approved(SHARD_2);

        sweepAt(LONG_AFTER);

        assertThat(shard.queryForMap("SELECT status, version FROM booking WHERE booking_id = ?", broken))
                .isEqualTo(Map.of("status", "APPROVED", "version", 2));
        assertThat(shard.queryForList("SELECT aggregate_id FROM outbox_event", String.class)).containsExactly(next.toString());
    }

    /** A whole batch that fails must not be read again in the same turn: the job would never end, and it shares its thread. */
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD) // the loop ignores an interrupt
    void aFullBatchThatFailsDoesNotKeepTheJobBusy() {
        for (int i = 0; i < 100; i++) {
            approved(SHARD_2);
        }
        shard.update("UPDATE booking SET check_in = '2027-01-08', check_out = '2027-01-10'"); // they go first
        shard.update("INSERT INTO booking_status_history (booking_id, version, change_kind, to_status, actor) "
                + "SELECT booking_id, 3, 'STATUS', 'APPROVED', 'SYSTEM' FROM booking");
        UUID next = approved(SHARD_2);

        sweepAt(LONG_AFTER);

        assertThat(shard.queryForList("SELECT booking_id FROM booking WHERE status = 'COMPLETED'", UUID.class))
                .containsExactly(next);
    }

    /** A request never expires, so it can be approved after its stay (PP-BOOK-S02). */
    @Test
    void aBookingThatIsApprovedAfterItsStayIsCompletedInTheNextTurn() {
        var seeded = BookingFixture.pending(DATABASES_UNDER_TEST.directory(), shard, SHARD_2);
        shard.update("UPDATE booking SET check_in = current_date - 5, check_out = current_date - 3");
        sweepAt(LONG_AFTER);
        assertThat(statuses(shard)).containsExactly("PENDING");

        var outcomes = new BookingOutcomes(DATABASES_UNDER_TEST, new EnvelopeCodec());
        var moneyReturn = new MoneyReturn(new EnvelopeCodec());
        new ReceptionistBookingService(DATABASES_UNDER_TEST, new ShardRouter(DATABASES_UNDER_TEST), outcomes,
                new BookingCancellation(moneyReturn, outcomes), moneyReturn).approve(seeded.provider(), seeded.booking());
        sweepAt(LONG_AFTER);

        assertThat(statuses(shard)).containsExactly("COMPLETED");
    }

    /** The service was off for some days. The bookings do not fit in one batch, and many end on the same day. */
    @Test
    void allMissedBookingsAreCompletedInOneTurn() {
        for (int i = 0; i < 205; i++) {
            approved(SHARD_2);
        }

        sweepAt(LONG_AFTER);

        assertThat(statuses(shard)).hasSize(205).containsOnly("COMPLETED");
        assertThat(events(shard)).isEqualTo(205);
    }

    @Test
    void aBrokenShardDoesNotStopTheOtherOne() {
        JdbcTemplate first = DATABASES_UNDER_TEST.shard(SHARD_1);
        approved(SHARD_1);
        approved(SHARD_2);
        first.execute("ALTER TABLE booking RENAME TO booking_gone");
        try {
            sweepAt(LONG_AFTER);
        } finally {
            first.execute("ALTER TABLE booking_gone RENAME TO booking");
        }

        assertThat(statuses(first)).containsExactly("APPROVED");
        assertThat(statuses(shard)).containsExactly("COMPLETED");
        sweepAt(LONG_AFTER);
        assertThat(statuses(first)).containsExactly("COMPLETED");
    }

    /** Hold expiry runs on the same thread, so a database that does not answer may cost one timeout (2 s), not one each. */
    @Test
    void aDatabaseThatDoesNotAnswerIsAskedOnlyOnce() {
        for (int i = 0; i < 3; i++) {
            approved(SHARD_2);
        }
        var blocked = new TransactionTemplate(new JdbcTransactionManager(shard.getDataSource()));

        long took = blocked.execute(status -> {
            shard.execute("LOCK TABLE outbox_event IN SHARE MODE"); // it can be read, but not written
            long start = System.nanoTime();
            try (var thread = Executors.newSingleThreadExecutor()) {
                thread.submit(() -> sweepAt(LONG_AFTER));
            }
            return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        });

        assertThat(took).isBetween(1_500L, 3_900L);
        assertThat(statuses(shard)).containsOnly("APPROVED");
        sweepAt(LONG_AFTER);
        assertThat(statuses(shard)).containsOnly("COMPLETED");
    }

    @RepeatedTest(5)
    void twoInstancesCompleteEachBookingOnce() throws Exception {
        for (int i = 0; i < 20; i++) {
            approved(SHARD_2);
        }
        var start = new CyclicBarrier(2);
        Callable<Void> instance = () -> {
            start.await(5, TimeUnit.SECONDS);
            sweepAt(LONG_AFTER);
            return null;
        };
        try (var pool = Executors.newFixedThreadPool(2)) {
            for (var done : pool.invokeAll(List.of(instance, instance), 15, TimeUnit.SECONDS)) {
                done.get();
            }
        }

        assertThat(shard.queryForList("SELECT DISTINCT status || ' ' || version FROM booking", String.class))
                .containsExactly("COMPLETED 3");
        assertThat(events(shard)).isEqualTo(20);
    }

    /** A paid booking for 10 to 12 January 2027 that the receptionist approved: version 2. */
    private static UUID approved(ShardId id) {
        JdbcTemplate database = DATABASES_UNDER_TEST.shard(id);
        UUID booking = BookingFixture.pending(DATABASES_UNDER_TEST.directory(), database, id).booking();
        database.update("UPDATE booking SET status = 'APPROVED', version = 2 WHERE booking_id = ?", booking);
        return booking;
    }

    private static void sweepAt(String now) {
        new StayCompletion(DATABASES_UNDER_TEST, new BookingOutcomes(DATABASES_UNDER_TEST, new EnvelopeCodec()),
                Clock.fixed(Instant.parse(now), ZoneOffset.UTC)).sweep();
    }

    private static List<String> statuses(JdbcTemplate database) {
        return database.queryForList("SELECT status FROM booking", String.class);
    }

    private static int events(JdbcTemplate database) {
        return database.queryForObject("SELECT count(*) FROM outbox_event", Integer.class);
    }
}
