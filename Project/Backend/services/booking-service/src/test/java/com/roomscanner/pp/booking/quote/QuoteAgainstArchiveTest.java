package com.roomscanner.pp.booking.quote;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.roomscanner.pp.booking.BookingDatabasesTestSupport;
import com.roomscanner.pp.booking.room.RoomArchiveCheck;
import com.roomscanner.pp.booking.room.RoomSnapshotProjector;
import com.roomscanner.pp.booking.room.RoomUpserted;
import com.roomscanner.pp.booking.shard.ShardRouter;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** A quote and an archive of one room at the same moment: only one of them may win (M2-66). */
class QuoteAgainstArchiveTest extends BookingDatabasesTestSupport {

    private final ShardRouter router = new ShardRouter(DATABASES_UNDER_TEST);
    private final RoomArchiveCheck check = new RoomArchiveCheck(DATABASES_UNDER_TEST, router);
    private final JdbcTemplate shard = DATABASES_UNDER_TEST.shard(SHARD_1);
    private final QuoteHoldWriter writer = new QuoteHoldWriter(shard);
    private final UUID branch = UUID.randomUUID();
    private final LocalDate arrival = LocalDate.now().plusDays(30);

    @BeforeEach
    void emptyTables() {
        emptyAllTables();
    }

    @Test
    void theCheckWaitsForARunningQuoteAndThenSeesItsHold() throws Exception {
        UUID room = addRoom();
        var tx = new TransactionTemplate(new JdbcTransactionManager(shard.getDataSource()));
        try (var pool = Executors.newSingleThreadExecutor()) {
            Future<RoomArchiveCheck.Result> asked = tx.execute(status -> {
                hold(room, "c-1");
                var answer = pool.submit(() -> check.closeIfFree(room, 1));
                // Commit the hold only once PostgreSQL confirms that the check waits for it.
                Awaitility.await().pollInSameThread().atMost(2, TimeUnit.SECONDS).until(() -> shard.queryForObject("""
                        SELECT EXISTS (SELECT 1 FROM pg_stat_activity
                            WHERE pg_backend_pid() = ANY(pg_blocking_pids(pid)))
                        """, Boolean.class));
                return answer;
            });
            assertThat(asked.get(5, TimeUnit.SECONDS)).isEqualTo(new RoomArchiveCheck.Result(room, 1, false, 0, 1));
        }
    }

    @Test
    void aClosedRoomTakesNoQuote() {
        UUID room = addRoom();
        assertThat(check.closeIfFree(room, 1).closed()).isTrue();

        assertThatThrownBy(() -> hold(room, "c-1")).isInstanceOf(QuoteRejected.class)
                .extracting("code").isEqualTo("ROOM_NOT_AVAILABLE");
    }

    @Test
    void aClosedRoomNeverHasAHold() throws Exception {
        int closed = 0;
        int held = 0;
        try (var pool = Executors.newFixedThreadPool(4)) {
            for (int round = 0; round < 60; round++) {
                UUID room = addRoom();
                var start = new CountDownLatch(1);
                var quotes = new ArrayList<Future<?>>();
                for (int i = 0; i < 3; i++) {
                    String customer = "c-" + i;
                    quotes.add(pool.submit(() -> {
                        start.await();
                        try {
                            hold(room, customer);
                        } catch (QuoteRejected closedFirst) {
                            // the room was closed before this quote
                        }
                        return null;
                    }));
                }
                var answer = pool.submit(() -> {
                    start.await();
                    return check.closeIfFree(room, 1);
                });
                start.countDown();
                for (var quote : quotes) {
                    quote.get(10, TimeUnit.SECONDS);
                }
                int holds = shard.queryForObject("SELECT count(*) FROM booking_quote WHERE room_id = ?", Integer.class, room);
                if (answer.get(10, TimeUnit.SECONDS).closed()) {
                    assertThat(holds).isZero();
                    closed++;
                } else {
                    assertThat(holds).isEqualTo(3); // refused, so the room stays open for everyone
                    held++;
                }
            }
        }
        assertThat(closed + held).isEqualTo(60);
    }

    private UUID addRoom() {
        UUID room = UUID.randomUUID();
        new RoomSnapshotProjector(DATABASES_UNDER_TEST, router).apply(new RoomUpserted(room, UUID.randomUUID(), branch,
                "Double", "ACTIVE", true, null, null, 5, 2, new RoomUpserted.Money(6000L, "USD"), "UTC", 1L));
        return room;
    }

    private void hold(UUID room, String customer) {
        writer.hold(branch, new QuoteRequest("qr-" + UUID.randomUUID(), customer, "platform-14", room.toString(),
                arrival, arrival.plusDays(2), 1, 2, 0), QuoteDiscount.STANDARD);
    }
}
