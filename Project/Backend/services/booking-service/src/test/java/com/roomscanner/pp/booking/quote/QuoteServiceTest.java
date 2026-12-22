package com.roomscanner.pp.booking.quote;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.roomscanner.pp.booking.BookingDatabasesTestSupport;
import com.roomscanner.pp.booking.quote.CustomerMembership.Tier;
import com.roomscanner.pp.booking.quote.QuoteDirectory.Bound;
import com.roomscanner.pp.booking.room.RoomSnapshotProjector;
import com.roomscanner.pp.booking.room.RoomUpserted;
import com.roomscanner.pp.booking.shard.ShardId;
import com.roomscanner.pp.booking.shard.ShardRouter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class QuoteServiceTest extends BookingDatabasesTestSupport {
    private final UUID room = UUID.randomUUID();
    private final UUID branch = UUID.randomUUID();
    private final LocalDate arrival = LocalDate.of(2027, 1, 10);
    private final AtomicInteger calls = new AtomicInteger();
    private final AtomicInteger lookups = new AtomicInteger();
    private final QuoteService.MembershipLookup standard = customer -> {
        lookups.incrementAndGet();
        return new CustomerMembership(customer, Tier.STANDARD, null);
    };
    /** What CP-04 answers; a test replaces it. */
    private QuoteService.MembershipLookup cp = standard;
    private final JdbcTemplate shard = DATABASES_UNDER_TEST.shard(SHARD_1);
    private final QuoteRequest request = request("c-9", 0);

    @BeforeEach
    void reset() {
        emptyAllTables();
        new RoomSnapshotProjector(DATABASES_UNDER_TEST, new ShardRouter(DATABASES_UNDER_TEST))
                .apply(new RoomUpserted(room, UUID.randomUUID(), branch, "Double", "ACTIVE", true,
                        null, null, 5, 2, new RoomUpserted.Money(12000L, "USD"), "America/New_York", 1L));
    }

    private QuoteRequest request(String customer, int children) {
        return new QuoteRequest("qr-001", customer, "platform-14", room.toString(),
                arrival, arrival.plusDays(1), 1, 1, children);
    }

    private QuoteService service(QuoteService.HoldWriter writer) {
        return new QuoteService(new QuoteDirectory(DATABASES_UNDER_TEST), DATABASES_UNDER_TEST, cp, writer);
    }

    private void hold(JdbcTemplate db, QuoteRequest command, Bound route, CustomerMembership membership) {
        calls.incrementAndGet();
        UUID id = UUID.randomUUID();
        db.update("""
                INSERT INTO booking_quote (quote_id, platform_code, quote_request_id, request_hash, customer_id,
                    branch_id, room_id, check_in, check_out, quantity, adults, children, membership,
                    subtotal_amount, total_amount, currency, hold_status, expires_at, provider_id)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 1, 1, 0, 'STANDARD', 12000, 12000, 'USD', 'HELD',
                    now() + interval '10 minutes', (SELECT provider_id FROM room_snapshot WHERE room_id = ?))
                """, id, command.platformId(), command.quoteRequestId(), route.requestHash(), command.customerId(),
                route.branchId(), room, command.checkIn(), command.checkOut(), room);
        db.update("""
                INSERT INTO room_inventory_day (room_id, stay_date, branch_id, total_quantity, held_quantity)
                VALUES (?, ?, ?, 5, 1)
                """, room, arrival, branch);
        db.update("INSERT INTO quote_hold_night (quote_id, stay_date, room_id, quantity) VALUES (?, ?, ?, 1)",
                id, arrival, room);
    }

    @Test
    void simultaneousInstancesReturnOneCommittedQuote() throws Exception {
        var start = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return service(this::hold).handle(request);
            });
            var second = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return service(this::hold).handle(request);
            });
            var reply = first.get(10, TimeUnit.SECONDS);
            assertThat(reply.data()).isNotNull();
            assertThat(second.get(10, TimeUnit.SECONDS)).isEqualTo(reply);
            assertThat(service(this::hold).handle(request)).isEqualTo(reply);
        }
        assertThat(calls.get()).isOne();
        assertThat(shard.queryForObject("SELECT count(*) FROM quote_hold_night", Integer.class)).isOne();
        assertThat(shard.queryForObject("SELECT held_quantity FROM room_inventory_day", Integer.class)).isOne();
    }

    @Test
    void pastExpiryIsNeverExtended() {
        var original = service((db, command, route, membership) -> {
            hold(db, command, route, membership);
            db.update("UPDATE booking_quote SET expires_at = now() - interval '1 day'");
        }).handle(request);
        assertThat(original.data().expiresAt()).isBefore(java.time.Instant.now());
        assertThat(service(this::hold).handle(request)).isEqualTo(original);
        assertThat(calls.get()).isOne();
    }

    @ParameterizedTest
    @ValueSource(strings = {"EXPIRED", "CONVERTED", "RELEASED"})
    void replayPreservesOriginalReplyWithoutReopeningHold(String state) {
        var original = service(this::hold).handle(request);
        assertThat(original.data()).isNotNull();
        shard.update("UPDATE booking_quote SET hold_status = ?", state);
        shard.update("UPDATE room_inventory_day SET held_quantity = 0");
        shard.update("UPDATE room_snapshot SET price_amount = 99999, provider_id = ?", UUID.randomUUID());
        assertThat(service(this::hold).handle(request)).isEqualTo(original);
        assertThat(calls.get()).isOne();
        assertThat(shard.queryForObject("SELECT hold_status FROM booking_quote", String.class)).isEqualTo(state);
        assertThat(shard.queryForObject("SELECT held_quantity FROM room_inventory_day", Integer.class)).isZero();
    }

    @Test
    void inconsistentHoldCannotCommitEvenIfWriterCopiesTheRequestHash() {
        var result = service((db, command, route, membership) -> {
            hold(db, command, route, membership);
            db.update("UPDATE booking_quote SET check_out = check_out + 1");
        }).handle(request);
        assertThat(result.error().code()).isEqualTo("TEMPORARILY_UNAVAILABLE");
        assertThat(shard.queryForObject("SELECT count(*) FROM quote_hold_night", Integer.class)).isZero();
        assertThat(service(this::hold).handle(request).data()).isNotNull();
    }

    @Test
    void failedWriteRollsBackButBindingSurvivesUntilRetry() {
        var failed = service((db, command, route, membership) -> {
            hold(db, command, route, membership);
            throw new TransientDataAccessResourceException("outage");
        }).handle(request);
        assertThat(failed.error().code()).isEqualTo("TEMPORARILY_UNAVAILABLE");
        assertThat(failed.error().retryable()).isTrue();
        assertThat(shard.queryForObject("SELECT count(*) FROM booking_quote", Integer.class)).isZero();
        assertThat(shard.queryForObject("SELECT count(*) FROM room_inventory_day", Integer.class)).isZero();
        var retry = service(this::hold);
        assertThat(retry.handle(request("other", 0)).error().code()).isEqualTo("IDEMPOTENCY_CONFLICT");
        assertThat(retry.handle(request("c-9", 1)).error().code()).isEqualTo("IDEMPOTENCY_CONFLICT");
        assertThat(retry.handle(request).data()).isNotNull();
        assertThat(calls.get()).isEqualTo(2);
    }

    private QuoteRequest guests(int quantity, int adults, int children) {
        return new QuoteRequest("qr-001", "c-9", "platform-14", room.toString(),
                arrival, arrival.plusDays(1), quantity, adults, children);
    }

    private void assertNothingStoredAndNoWrite() {
        assertThat(calls.get()).isZero();
        assertThat(shard.queryForObject("SELECT count(*) FROM booking_quote", Integer.class)).isZero();
        assertThat(shard.queryForObject("SELECT count(*) FROM room_inventory_day", Integer.class)).isZero();
    }

    @Test
    void moreRoomsThanGuestsIsAFinalErrorAndHoldsNothing() {
        var reply = service(this::hold).handle(guests(3, 1, 1));
        assertThat(reply.error().code()).isEqualTo("QUANTITY_EXCEEDS_GUESTS");
        assertThat(reply.error().retryable()).isFalse();
        assertNothingStoredAndNoWrite();
    }

    @Test
    void guestsAboveTheCapacityOfTheRequestedRoomsIsAFinalError() {
        // The room sleeps 2. One room for 3 guests does not fit; two rooms for 4 guests do.
        var reply = service(this::hold).handle(guests(1, 2, 1));
        assertThat(reply.error().code()).isEqualTo("GUESTS_EXCEED_CAPACITY");
        assertThat(reply.error().retryable()).isFalse();
        assertNothingStoredAndNoWrite();
    }

    @Test
    void guestsThatExactlyFillTheRoomsReachTheWriter() {
        // The room sleeps 2: one room for 2 guests, and two rooms for 4 guests, are exactly full.
        // The writer only counts: the stored row would not match these guest numbers, which is not under test here.
        service((db, command, route, membership) -> calls.incrementAndGet()).handle(guests(1, 1, 1));
        service((db, command, route, membership) -> calls.incrementAndGet()).handle(new QuoteRequest("qr-002", "c-9", "platform-14",
                room.toString(), arrival, arrival.plusDays(1), 2, 2, 2));
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void aRejectionFromTheWriterIsFinalAndRollsTheHoldBack() {
        var reply = service((db, command, route, membership) -> {
            hold(db, command, route, membership);
            throw new QuoteRejected("ROOM_NOT_AVAILABLE", "Not enough free rooms");
        }).handle(request);
        assertThat(reply.error().code()).isEqualTo("ROOM_NOT_AVAILABLE");
        assertThat(reply.error().retryable()).isFalse();
        assertThat(shard.queryForObject("SELECT count(*) FROM booking_quote", Integer.class)).isZero();
        assertThat(shard.queryForObject("SELECT count(*) FROM room_inventory_day", Integer.class)).isZero();
        // The key is not burned: the same request can still succeed once rooms are free.
        assertThat(service(this::hold).handle(request).data()).isNotNull();
    }

    @Test
    void aMissingSnapshotIsATechnicalFailureNotAnAnswerAboutTheRoom() {
        shard.update("DELETE FROM room_snapshot");
        var reply = service(this::hold).handle(request);
        assertThat(reply.error().code()).isEqualTo("TEMPORARILY_UNAVAILABLE");
        assertThat(reply.error().retryable()).isTrue();
        assertNothingStoredAndNoWrite();
    }

    @Test
    void aDirectoryOutageIsRetryableAndNeverARejection() {
        var down = new QuoteDirectory(DATABASES_UNDER_TEST) {
            @Override
            Claim claim(QuoteRequest command) {
                throw new TransientDataAccessResourceException("directory outage");
            }
        };
        var reply = new QuoteService(down, DATABASES_UNDER_TEST, cp, this::hold).handle(request);
        assertThat(reply.error().code()).isEqualTo("TEMPORARILY_UNAVAILABLE");
        assertThat(reply.error().retryable()).isTrue();
        assertNothingStoredAndNoWrite();
    }

    @Test
    void aShardThatIsNotConfiguredIsATechnicalFailure() {
        var misrouted = new QuoteDirectory(DATABASES_UNDER_TEST) {
            @Override
            Claim claim(QuoteRequest command) {
                return new Bound(branch, ShardId.of(99), command.stayHash());
            }
        };
        var reply = new QuoteService(misrouted, DATABASES_UNDER_TEST, cp, this::hold).handle(request);
        assertThat(reply.error().code()).isEqualTo("TEMPORARILY_UNAVAILABLE");
        assertThat(reply.error().retryable()).isTrue();
        assertNothingStoredAndNoWrite();
    }

    @Test
    void theWriterGetsTheMembershipCpReturnedAndAResendDoesNotAskAgain() {
        var premium = new CustomerMembership("c-9", Tier.PREMIUM, Instant.parse("2027-11-27T02:00:00Z"));
        cp = customer -> {
            assertThat(customer).isEqualTo("c-9");
            lookups.incrementAndGet();
            return premium;
        };
        var seen = new AtomicReference<CustomerMembership>();
        QuoteService.HoldWriter writer = (db, command, route, membership) -> {
            seen.set(membership);
            hold(db, command, route, membership);
        };

        var first = service(writer).handle(request);

        assertThat(first.data()).isNotNull();
        assertThat(seen.get()).isEqualTo(premium);
        assertThat(service(writer).handle(request)).isEqualTo(first);
        assertThat(lookups.get()).isOne();
    }

    @Test
    void eachNewQuoteOfTheSameCustomerAsksCpAgain() {
        service(this::hold).handle(request);
        service((db, command, route, membership) -> calls.incrementAndGet()).handle(new QuoteRequest("qr-002", "c-9",
                "platform-14", room.toString(), arrival, arrival.plusDays(1), 1, 1, 0));
        assertThat(lookups.get()).isEqualTo(2);
    }

    @Test
    void noMembershipAnswerIsRetryableStoresNothingAndTheResendRunsTheQuoteAgain() {
        cp = customer -> {
            throw new QuoteUnavailable("CP-04 got no reply in time");
        };
        var reply = service(this::hold).handle(request);
        assertThat(reply.error().code()).isEqualTo("TEMPORARILY_UNAVAILABLE");
        assertThat(reply.error().retryable()).isTrue();
        assertNothingStoredAndNoWrite();

        cp = standard;
        // Contract 4.3 step 3: the claim stays, so a changed body still conflicts.
        assertThat(service(this::hold).handle(request("c-9", 1)).error().code()).isEqualTo("IDEMPOTENCY_CONFLICT");
        assertThat(service(this::hold).handle(request).data()).isNotNull();
    }

    @Test
    void aCustomerCpDoesNotKnowIsAFinalErrorAndHoldsNothing() {
        cp = customer -> {
            throw new QuoteRejected("CUSTOMER_NOT_FOUND", "Customer not found");
        };
        var reply = service(this::hold).handle(request);
        assertThat(reply.error().code()).isEqualTo("CUSTOMER_NOT_FOUND");
        assertThat(reply.error().retryable()).isFalse();
        assertNothingStoredAndNoWrite();
    }

    @Test
    void guestRulesAreAnsweredBeforeCpIsAsked() {
        assertThat(service(this::hold).handle(guests(3, 1, 1)).error().code()).isEqualTo("QUANTITY_EXCEEDS_GUESTS");
        assertThat(lookups.get()).isZero();
    }

    @Test
    void cpIsAskedOutsideTheTransactionSoNoLockWaitsForIt() {
        cp = customer -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return standard.lookUp(customer);
        };
        assertThat(service(this::hold).handle(request).data()).isNotNull();
        assertThat(lookups.get()).isOne();
    }

    @Test
    void aClosedRoomIsAFinalErrorEvenWhenCpIsSilent() {
        shard.update("UPDATE room_snapshot SET bookable = false");
        cp = customer -> {
            throw new QuoteUnavailable("CP-04 got no reply in time");
        };
        var reply = service(this::hold).handle(request);
        assertThat(reply.error().code()).isEqualTo("ROOM_NOT_AVAILABLE");
        assertThat(reply.error().retryable()).isFalse();
        assertNothingStoredAndNoWrite();
    }

    @Test
    void aCapacityLoweredWhileCpAnswersIsSeenBeforeTheHold() {
        cp = customer -> {
            shard.update("UPDATE room_snapshot SET capacity = 1");
            return standard.lookUp(customer);
        };
        assertThat(service(this::hold).handle(guests(1, 2, 0)).error().code()).isEqualTo("GUESTS_EXCEED_CAPACITY");
        assertNothingStoredAndNoWrite();
    }
}
