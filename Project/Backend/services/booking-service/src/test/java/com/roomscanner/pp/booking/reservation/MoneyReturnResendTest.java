package com.roomscanner.pp.booking.reservation;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.roomscanner.pp.booking.BookingDatabasesTestSupport;
import com.roomscanner.pp.booking.shard.ShardRouter;
import com.roomscanner.pp.messaging.EnvelopeCodec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** When and how an open money return is sent to CP again, on real databases. */
class MoneyReturnResendTest extends BookingDatabasesTestSupport {

    private final JdbcTemplate shard = DATABASES_UNDER_TEST.shard(SHARD_2);
    private final MoneyReturn moneyReturn = new MoneyReturn(new EnvelopeCodec());
    private final MoneyReturnResend resend = new MoneyReturnResend(DATABASES_UNDER_TEST, moneyReturn);
    private BookingFixture seeded;

    @BeforeEach
    void aPaidBooking() {
        emptyAllTables();
        seedABooking();
    }

    private void seedABooking() {
        seeded = BookingFixture.pending(DATABASES_UNDER_TEST.directory(), shard, SHARD_2);
        shard.update("UPDATE booking SET check_in = current_date + 10, check_out = current_date + 11 WHERE booking_id = ?",
                seeded.booking());
        shard.update("""
                INSERT INTO room_inventory_day (room_id, stay_date, branch_id, total_quantity, reserved_quantity)
                SELECT room_id, check_in, branch_id, 3, 1 FROM booking WHERE booking_id = ?
                """, seeded.booking());
    }

    /** CP refuses the same key with other content. An escrow payment is REFUND_PENDING by now, still the same request. */
    @ParameterizedTest
    @CsvSource({"SUCCEEDED, PENDING", "CAPTURED_HELD, PENDING", "SUCCEEDED, UNKNOWN_REQUIRES_RECONCILIATION"})
    void anOpenReturnIsSentAgainWithTheSameContent(String payment, String status) throws Exception {
        cancel(payment);
        shard.update("UPDATE payment_operation SET status = ?", status);
        lastSentSecondsAgo(61);

        resend.sweep();
        resend.sweep(); // it waits for the outbox and for the next turn

        List<JsonNode> sent = requests();
        assertThat(sent).hasSize(2);
        JsonNode first = sent.getFirst();
        JsonNode second = sent.getLast();
        assertThat(second.path("payload")).isEqualTo(first.path("payload"));
        assertThat(second.path("correlationId")).isEqualTo(first.path("correlationId"));
        assertThat(second.path("messageId")).isNotEqualTo(first.path("messageId"));
        assertThat(second.path("attempt").asInt()).isEqualTo(2);
        assertThat(shard.queryForList("SELECT attempts FROM payment_operation", Integer.class)).containsExactly(2);
        assertThat(shard.queryForObject("SELECT version FROM booking", Integer.class)).isEqualTo(2); // nothing new for CP-01
    }

    /** PP still has to learn how the release ended, so a cancellation does not stop it from being sent again. */
    @Test
    void anOpenReleaseIsSentAgainWithTheSameContentAlsoAfterACancellation() throws Exception {
        shard.update("UPDATE payment SET status = 'CAPTURED_HELD'");
        receptionist().approve(seeded.provider(), seeded.booking());
        lastSentSecondsAgo(61);
        resend.sweep();
        receptionist().cancel(seeded.provider(), seeded.booking(), "Closed", "APPROVED");
        lastSentSecondsAgo(121);
        resend.sweep();

        List<JsonNode> releases = requests().stream()
                .filter(sent -> sent.at("/payload/operation").asText().equals("RELEASE")).toList();
        assertThat(releases).extracting(sent -> sent.path("attempt").asInt()).containsExactly(1, 2, 3);
        assertThat(releases).extracting(sent -> sent.path("payload")).containsOnly(releases.getFirst().path("payload"));
        assertThat(requests()).hasSize(5); // and the refund, twice
    }

    @ParameterizedTest // the wait after that many sends: 1, 2, 4 ... 32 minutes, then one hour
    @CsvSource({"1, 60", "2, 120", "6, 1920", "7, 3600", "5000, 3600"})
    void theWaitDoublesUpToOneHour(int attempts, int seconds) throws Exception {
        cancel("SUCCEEDED");
        shard.update("UPDATE payment_operation SET attempts = ?", attempts);

        lastSentSecondsAgo(seconds - 20);
        resend.sweep();
        assertThat(requests()).hasSize(1);

        lastSentSecondsAgo(seconds + 1);
        resend.sweep();
        assertThat(requests()).hasSize(2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"SUCCEEDED", "FAILED", "UNSUPPORTED"})
    void aReturnWithAFinalResultIsNotSentAgain(String status) throws Exception {
        cancel("SUCCEEDED");
        shard.update("UPDATE payment_operation SET status = ?", status);
        lastSentSecondsAgo(7200);

        resend.sweep();

        assertThat(requests()).hasSize(1);
    }

    @Test
    void aRequestThatIsStillInTheOutboxIsNotAddedTwice() throws Exception {
        cancel("SUCCEEDED");
        lastSentSecondsAgo(7200);
        shard.update("UPDATE outbox_event SET published_at = NULL");

        resend.sweep();

        assertThat(requests()).hasSize(1);
    }

    @Test
    void aChangedAmountIsNeverSentUnderTheSameKey() throws Exception {
        cancel("SUCCEEDED");
        shard.update("UPDATE payment SET gateway_amount = 1");
        lastSentSecondsAgo(7200);

        resend.sweep();

        assertThat(requests()).hasSize(1);
        assertThat(shard.queryForObject("SELECT attempts FROM payment_operation", Integer.class)).isEqualTo(1);
    }

    @Test
    void aReturnThatCannotBeSentDoesNotStopTheNextOne() throws Exception {
        cancel("SUCCEEDED");
        shard.update("UPDATE payment SET gateway_amount = 1");
        shard.update("UPDATE payment_operation SET updated_at = now() - interval '1 day'"); // the oldest goes first
        seedABooking();
        cancel("SUCCEEDED");
        shard.update("UPDATE outbox_event SET published_at = now()");
        shard.update("UPDATE payment_operation SET updated_at = updated_at - interval '2 minutes'");

        resend.sweep();

        assertThat(requests()).hasSize(3);
        assertThat(requests().getLast().at("/payload/bookingId").asText()).isEqualTo(seeded.booking().toString());
    }

    @Test
    void aBrokenShardDoesNotStopTheOtherOne() throws Exception {
        cancel("SUCCEEDED");
        lastSentSecondsAgo(61);
        JdbcTemplate first = DATABASES_UNDER_TEST.shard(SHARD_1);
        first.execute("ALTER TABLE payment_operation RENAME TO payment_operation_gone");
        try {
            resend.sweep();
        } finally {
            first.execute("ALTER TABLE payment_operation_gone RENAME TO payment_operation");
        }

        assertThat(requests()).hasSize(2);
    }

    /** Hold expiry runs on the same thread, so a database that does not answer may cost one timeout (2 s), not one each. */
    @Test
    void aDatabaseThatDoesNotAnswerIsAskedOnlyOnce() throws Exception {
        cancel("SUCCEEDED");
        for (int i = 0; i < 2; i++) {
            seedABooking();
            cancel("SUCCEEDED");
        }
        lastSentSecondsAgo(61);
        var blocked = new TransactionTemplate(new JdbcTransactionManager(shard.getDataSource()));

        long took = blocked.execute(status -> {
            shard.execute("LOCK TABLE outbox_event IN SHARE MODE"); // it can be read, but not written
            long start = System.nanoTime();
            resendOnAnotherThread();
            return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        });

        assertThat(took).isBetween(1_500L, 3_900L);
        assertThat(requests()).hasSize(3);
        resend.sweep();
        assertThat(requests()).hasSize(6);
    }

    private void resendOnAnotherThread() {
        try (var thread = Executors.newSingleThreadExecutor()) {
            thread.submit(resend::sweep);
        }
    }

    @RepeatedTest(5)
    void twoInstancesSendItOnce() throws Exception {
        cancel("SUCCEEDED");
        lastSentSecondsAgo(61);
        var start = new CyclicBarrier(2);
        Callable<Void> instance = () -> {
            start.await(5, TimeUnit.SECONDS);
            resend.sweep();
            return null;
        };
        try (var pool = Executors.newFixedThreadPool(2)) {
            for (var done : pool.invokeAll(List.of(instance, instance), 15, TimeUnit.SECONDS)) {
                done.get();
            }
        }
        assertThat(requests()).hasSize(2);
    }

    /** The other instance finished after this one had found the return. */
    @Test
    void aReturnThatWasJustSentAgainIsLeftAlone() throws Exception {
        cancel("SUCCEEDED");
        UUID operation = shard.queryForObject("SELECT operation_id FROM payment_operation", UUID.class);
        var transaction = new TransactionTemplate(new JdbcTransactionManager(shard.getDataSource()));

        transaction.executeWithoutResult(status -> moneyReturn.resend(shard, operation, 1));
        transaction.executeWithoutResult(status -> moneyReturn.resend(shard, operation, 1));

        assertThat(requests()).hasSize(2);
    }

    private void cancel(String paymentStatus) {
        shard.update("UPDATE payment SET status = ? WHERE booking_id = ?", paymentStatus, seeded.booking());
        receptionist().cancel(seeded.provider(), seeded.booking(), "Closed", "PENDING");
    }

    private ReceptionistBookingService receptionist() {
        var outcomes = new BookingOutcomes(DATABASES_UNDER_TEST, new EnvelopeCodec());
        return new ReceptionistBookingService(DATABASES_UNDER_TEST, new ShardRouter(DATABASES_UNDER_TEST), outcomes,
                new BookingCancellation(moneyReturn, outcomes), moneyReturn);
    }

    /** The first request reached Kafka, and that was so long ago. */
    private void lastSentSecondsAgo(int seconds) {
        shard.update("UPDATE outbox_event SET published_at = now()");
        shard.update("UPDATE payment_operation SET updated_at = now() - make_interval(secs => ?)", seconds);
    }

    private List<JsonNode> requests() throws Exception {
        var json = new ObjectMapper();
        var found = new ArrayList<JsonNode>();
        for (String text : shard.queryForList("""
                SELECT payload::text FROM outbox_event WHERE topic = 'rs.cp.payment.command.request' ORDER BY seq
                """, String.class)) {
            found.add(json.readTree(text));
        }
        return found;
    }
}
