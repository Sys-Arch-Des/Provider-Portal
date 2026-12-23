package com.roomscanner.pp.booking.order;

import static com.roomscanner.pp.booking.order.OrderFixture.payload;
import static com.roomscanner.pp.booking.order.OrderFixture.request;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import com.roomscanner.pp.booking.BookingDatabasesTestSupport;
import com.roomscanner.pp.booking.order.OrderDirectory.Bound;
import com.roomscanner.pp.booking.order.OrderDirectory.Claim;
import com.roomscanner.pp.booking.order.OrderDirectory.Conflict;
import com.roomscanner.pp.booking.order.OrderDirectory.Rejected;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class OrderDirectoryTest extends BookingDatabasesTestSupport {
    private final OrderDirectory first = new OrderDirectory(DATABASES_UNDER_TEST);
    private final OrderDirectory second = new OrderDirectory(DATABASES_UNDER_TEST);
    private final UUID quote = UUID.randomUUID();
    private final UUID branch = UUID.randomUUID();
    private final OrderRequest order = request(payload().put("quoteId", quote.toString()));

    @BeforeEach
    void reset() {
        emptyAllTables();
        DATABASES_UNDER_TEST.directory().update("INSERT INTO branch_shard_map (branch_id, shard_id) VALUES (?, 2)", branch);
    }

    private void addQuote() {
        DATABASES_UNDER_TEST.directory().update("""
                INSERT INTO booking_locator (ref_type, ref_value, branch_id, shard_id) VALUES ('QUOTE', ?, ?, 2)
                """, quote, branch);
    }

    @Test
    void anotherInstanceGetsTheSameRouteAndRefusesChangedContent() {
        addQuote();
        var expected = new Bound(branch, SHARD_2, order.requestHash());
        assertThat(first.claim(order)).isEqualTo(expected);
        assertThat(second.claim(order)).isEqualTo(expected);
        assertThat(second.claim(changed("captureReference", "other"))).isEqualTo(new Conflict());
        assertThat(second.claim(changed("customerId", "c-10"))).isEqualTo(new Conflict());
        assertThat(first.claim(order)).isEqualTo(expected);
        assertThat(claims()).isOne();
    }

    @Test
    void anUnknownQuoteIsAStoredDecision() {
        assertThat(first.claim(order)).isEqualTo(new Rejected("QUOTE_NOT_FOUND"));
        addQuote();
        assertThat(second.claim(order)).isEqualTo(new Rejected("QUOTE_NOT_FOUND"));
        assertThat(second.claim(changed("captureReference", "other"))).isEqualTo(new Conflict());
        assertThat(claims()).isOne();
    }

    @Test
    void anIdThatIsNotOneOfOursIsNotFoundInsteadOfADatabaseError() {
        assertThat(first.claim(request(payload()))).isEqualTo(new Rejected("QUOTE_NOT_FOUND"));
    }

    @Test
    void aBookingIdIsNotAQuote() {
        DATABASES_UNDER_TEST.directory().update("""
                INSERT INTO booking_locator (ref_type, ref_value, branch_id, shard_id) VALUES ('BOOKING', ?, ?, 2)
                """, quote, branch);
        assertThat(first.claim(order)).isEqualTo(new Rejected("QUOTE_NOT_FOUND"));
    }

    @Test
    void platformsAndOperationsHaveTheirOwnKeys() {
        addQuote();
        DATABASES_UNDER_TEST.directory().update("""
                INSERT INTO command_dispatch (origin_platform_code, command_type, business_key, verified_customer_id,
                    request_hash, state, rejection_code)
                VALUES ('platform-14', 'PP-08', 'o-1', 'c-9', repeat('a', 64), 'DIRECTORY_REJECTED', 'ROOM_NOT_FOUND')
                """);
        assertThat(first.claim(order)).isInstanceOf(Bound.class);
        assertThat(first.claim(changed("platformId", "other"))).isInstanceOf(Bound.class);
        assertThat(claims()).isEqualTo(2);
    }

    @Test
    void twoVersionsOfOneOrderAtTheSameTimeHaveOneWinner() throws Exception {
        addQuote();
        var start = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var one = pool.submit(() -> race(first, start, order));
            var two = pool.submit(() -> race(second, start, changed("captureReference", "other")));
            var results = List.of(one.get(10, TimeUnit.SECONDS), two.get(10, TimeUnit.SECONDS));
            assertThat(results).filteredOn(Bound.class::isInstance).hasSize(1);
            assertThat(results).contains(new Conflict());
        }
        assertThat(claims()).isOne();
    }

    private static Claim race(OrderDirectory directory, CyclicBarrier start, OrderRequest order) throws Exception {
        start.await(5, TimeUnit.SECONDS);
        return directory.claim(order);
    }

    private OrderRequest changed(String field, String value) {
        return request(payload().put("quoteId", quote.toString()).put(field, value));
    }

    private int claims() {
        return DATABASES_UNDER_TEST.directory().queryForObject(
                "SELECT count(*) FROM command_dispatch WHERE command_type = 'PP-04'", Integer.class);
    }
}
