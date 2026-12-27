package com.roomscanner.pp.booking.quote;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import com.roomscanner.pp.booking.BookingDatabasesTestSupport;
import com.roomscanner.pp.booking.quote.QuoteDirectory.Bound;
import com.roomscanner.pp.booking.quote.QuoteDirectory.Claim;
import com.roomscanner.pp.booking.quote.QuoteDirectory.Rejected;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class QuoteDirectoryTest extends BookingDatabasesTestSupport {
    private static final LocalDate ARRIVAL = LocalDate.of(2027, 1, 10);
    private final QuoteDirectory first = new QuoteDirectory(DATABASES_UNDER_TEST);
    private final QuoteDirectory second = new QuoteDirectory(DATABASES_UNDER_TEST);
    private final UUID room = UUID.randomUUID();
    private final UUID branch = UUID.randomUUID();

    @BeforeEach
    void reset() {
        emptyAllTables();
        DATABASES_UNDER_TEST.directory().update("INSERT INTO branch_shard_map (branch_id, shard_id) VALUES (?, 2)", branch);
    }

    private void addRoom() {
        DATABASES_UNDER_TEST.directory().update("""
                INSERT INTO room_locator (room_id, branch_id, source_version) VALUES (?, ?, 1)
                """, room, branch);
    }

    private QuoteRequest request(String customer, String platform, int children) {
        return new QuoteRequest("qr-001", customer, platform, room.toString(), ARRIVAL, ARRIVAL.plusDays(2), 1, 2, children);
    }

    @Test
    void anotherInstanceReusesTheBoundRouteAndRejectsChangedInput() {
        addRoom();
        var original = request("c-9", "platform-14", 0);
        var expected = new Bound(branch, SHARD_2, original.stayHash());
        assertThat(first.claim(original)).isEqualTo(expected);
        assertThat(second.claim(request("c-9", "platform-14", 0))).isEqualTo(expected);
        assertThat(second.claim(request("other", "platform-14", 0))).isEqualTo(new Rejected("IDEMPOTENCY_CONFLICT"));
        assertThat(second.claim(request("c-9", "platform-14", 1))).isEqualTo(new Rejected("IDEMPOTENCY_CONFLICT"));
        assertThat(first.claim(original)).isEqualTo(expected);
        assertThat(claimCount()).isOne();
    }

    @Test
    void missingRoomRejectionSurvivesLaterProjectionAndKeysAreScopedByPlatform() {
        var original = request("c-9", "platform-14", 0);
        assertThat(first.claim(original)).isEqualTo(new Rejected("ROOM_NOT_FOUND"));
        addRoom();
        assertThat(second.claim(original)).isEqualTo(new Rejected("ROOM_NOT_FOUND"));
        assertThat(second.claim(request("c-9", "other", 0))).isInstanceOf(Bound.class);
        assertThat(claimCount()).isEqualTo(2);
    }

    @Test
    void opaqueUnknownIdDoesNotCauseADatabaseCastError() {
        var example = new QuoteRequest("qr-001", "c-9", "platform-14", "r-3", ARRIVAL, ARRIVAL.plusDays(2), 1, 2, 0);
        assertThat(first.claim(example)).isEqualTo(new Rejected("ROOM_NOT_FOUND"));
        assertThat(first.claim(request("c-9", "platform-14", 0))).isEqualTo(new Rejected("IDEMPOTENCY_CONFLICT"));
    }

    @Test
    void concurrentChangedStayHasOnlyOneWinner() throws Exception {
        addRoom();
        var start = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var one = pool.submit(() -> race(first, start, 0));
            var two = pool.submit(() -> race(second, start, 1));
            var results = List.of(one.get(10, TimeUnit.SECONDS), two.get(10, TimeUnit.SECONDS));
            assertThat(results).filteredOn(Bound.class::isInstance).hasSize(1);
            assertThat(results).contains(new Rejected("IDEMPOTENCY_CONFLICT"));
        }
        assertThat(claimCount()).isOne();
    }

    private Claim race(QuoteDirectory directory, CyclicBarrier start, int children) throws Exception {
        start.await(5, TimeUnit.SECONDS);
        return directory.claim(request("c-9", "platform-14", children));
    }

    @Test
    void invalidDatesCannotConsumeTheKey() {
        assertThatThrownBy(() -> new QuoteRequest("qr", "c", "p", room.toString(), ARRIVAL, ARRIVAL, 1, 1, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(claimCount()).isZero();
    }

    private int claimCount() {
        return DATABASES_UNDER_TEST.directory().queryForObject("SELECT count(*) FROM command_dispatch", Integer.class);
    }

    @Test
    void aNonCanonicalRoomIdIsRoomNotFoundAtTheClaim() {
        addRoom();
        var upper = new QuoteRequest("qr-002", "c-9", "platform-14", room.toString().toUpperCase(),
                ARRIVAL, ARRIVAL.plusDays(2), 1, 2, 0);
        assertThat(first.claim(upper)).isEqualTo(new Rejected("ROOM_NOT_FOUND"));
    }
}
