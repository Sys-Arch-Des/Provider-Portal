package com.roomscanner.pp.booking.quote;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.roomscanner.pp.booking.BookingDatabasesTestSupport;
import com.roomscanner.pp.booking.quote.CustomerMembership.Tier;
import com.roomscanner.pp.booking.quote.DiscountClient.RoomDiscount;
import com.roomscanner.pp.booking.quote.QuoteDirectory.Bound;
import com.roomscanner.pp.booking.quote.QuoteResponse.Money;
import com.roomscanner.pp.booking.room.RoomSnapshotProjector;
import com.roomscanner.pp.booking.room.RoomUpserted;
import com.roomscanner.pp.booking.shard.ShardId;
import com.roomscanner.pp.booking.shard.ShardRouter;
import com.roomscanner.pp.messaging.Reply;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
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
    /** What the Discount Service answers; a test that expects a lookup replaces it. */
    private QuoteService.DiscountLookup discounts = (roomId, provider) -> {
        throw new AssertionError("unexpected discount lookup");
    };
    private Clock clock = at("2026-12-22T03:00:00Z");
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
        return new QuoteService(new QuoteDirectory(DATABASES_UNDER_TEST), DATABASES_UNDER_TEST, cp, discounts, writer, clock);
    }

    private void hold(JdbcTemplate db, QuoteRequest command, Bound route, QuoteDiscount discount) {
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
    void aQuoteIsAnsweredOnlyOncePp04CanFindIt() {
        var directory = DATABASES_UNDER_TEST.directory();
        directory.execute("ALTER TABLE booking_locator RENAME TO booking_locator_away");
        try {
            var failed = service(this::hold).handle(request);
            assertThat(failed.error().code()).isEqualTo("TEMPORARILY_UNAVAILABLE");
        } finally {
            directory.execute("ALTER TABLE booking_locator_away RENAME TO booking_locator");
        }
        // The hold was committed. The resend returns it, and stores the missing locator first.
        var reply = service(this::hold).handle(request);
        assertThat(calls.get()).isOne();
        assertThat(new ShardRouter(DATABASES_UNDER_TEST).shardForQuote(UUID.fromString(reply.data().quoteId())))
                .isEqualTo(SHARD_1);
        assertThat(service(this::hold).handle(request)).isEqualTo(reply);
        assertThat(directory.queryForObject("SELECT count(*) FROM booking_locator", Integer.class)).isOne();
    }

    @Test
    void pastExpiryIsNeverExtended() {
        var original = service((db, command, route, discount) -> {
            hold(db, command, route, discount);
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
        var result = service((db, command, route, discount) -> {
            hold(db, command, route, discount);
            db.update("UPDATE booking_quote SET check_out = check_out + 1");
        }).handle(request);
        assertThat(result.error().code()).isEqualTo("TEMPORARILY_UNAVAILABLE");
        assertThat(shard.queryForObject("SELECT count(*) FROM quote_hold_night", Integer.class)).isZero();
        assertThat(service(this::hold).handle(request).data()).isNotNull();
    }

    @Test
    void failedWriteRollsBackButBindingSurvivesUntilRetry() {
        var failed = service((db, command, route, discount) -> {
            hold(db, command, route, discount);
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
        service((db, command, route, discount) -> calls.incrementAndGet()).handle(guests(1, 1, 1));
        service((db, command, route, discount) -> calls.incrementAndGet()).handle(new QuoteRequest("qr-002", "c-9", "platform-14",
                room.toString(), arrival, arrival.plusDays(1), 2, 2, 2));
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void aRejectionFromTheWriterIsFinalAndRollsTheHoldBack() {
        var reply = service((db, command, route, discount) -> {
            hold(db, command, route, discount);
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
        var reply = new QuoteService(down, DATABASES_UNDER_TEST, cp, discounts, this::hold, clock).handle(request);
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
        var reply = new QuoteService(misrouted, DATABASES_UNDER_TEST, cp, discounts, this::hold, clock).handle(request);
        assertThat(reply.error().code()).isEqualTo("TEMPORARILY_UNAVAILABLE");
        assertThat(reply.error().retryable()).isTrue();
        assertNothingStoredAndNoWrite();
    }

    private void premiumUntil(String until) {
        cp = customer -> {
            lookups.incrementAndGet();
            return new CustomerMembership(customer, Tier.PREMIUM, until == null ? null : Instant.parse(until));
        };
    }

    /** The real pricing and hold, as PP-08 will run them. */
    private QuoteResponse quote(QuoteRequest command) {
        var reply = service((db, r, route, discount) -> {
            calls.incrementAndGet();
            new QuoteHoldWriter(db).hold(route.branchId(), r, discount);
        }).handle(command);
        assertThat(reply.data()).as("%s", reply.error()).isNotNull();
        return reply.data();
    }

    private static Money usd(long amount) {
        return new Money(amount, "USD");
    }

    @Test
    void anEligiblePremiumGetsTheContractExampleFrozenAndAResendAsksNobody() {
        shard.update("UPDATE room_snapshot SET price_amount = 6667");
        UUID provider = shard.queryForObject("SELECT provider_id FROM room_snapshot", UUID.class);
        UUID packageId = UUID.randomUUID();
        var discountLookups = new AtomicInteger();
        premiumUntil("2026-12-22T03:00:00.001Z"); // 1 ms after the quote time
        discounts = (roomId, providerId) -> {
            assertThat(roomId).isEqualTo(room);
            assertThat(providerId).isEqualTo(provider);
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            discountLookups.incrementAndGet();
            return new RoomDiscount(roomId, providerId, packageId, new BigDecimal("10.00"));
        };
        var twoNights = new QuoteRequest("qr-001", "c-9", "platform-14", room.toString(),
                arrival, arrival.plusDays(2), 1, 2, 0);

        var first = quote(twoNights);

        assertThat(first.membership()).isEqualTo("PREMIUM");
        assertThat(first.discountPackageId()).isEqualTo(packageId.toString());
        assertThat(first.subtotalAmount()).isEqualTo(usd(13334));
        assertThat(first.discountAmount()).isEqualTo(usd(1334));
        assertThat(first.totalAmount()).isEqualTo(usd(12000));
        assertThat(shard.queryForObject("SELECT discount_percent FROM booking_quote", BigDecimal.class))
                .isEqualByComparingTo("10");

        shard.update("UPDATE room_snapshot SET price_amount = 99999");
        assertThat(quote(twoNights)).isEqualTo(first);
        assertThat(lookups.get()).isOne();
        assertThat(discountLookups.get()).isOne();
        assertThat(calls.get()).isOne();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"2026-12-22T03:00:00Z", "2026-12-22T02:59:59Z"})
    void aPremiumWithNoDateOrEndingAtOrBeforeTheQuoteTimePaysAsStandardAndDiscountIsNotAsked(String until) {
        premiumUntil(until);

        var quote = quote(request);

        assertThat(quote.membership()).isEqualTo("STANDARD");
        assertThat(quote.discountPackageId()).isNull();
        assertThat(quote.discountAmount()).isEqualTo(usd(0));
        assertThat(quote.totalAmount()).isEqualTo(quote.subtotalAmount()).isEqualTo(usd(12000));
    }

    @Test
    void theQuoteTimeIsTakenAfterCpAnswered() {
        var now = new AtomicReference<>(Instant.parse("2026-12-22T03:00:00Z"));
        cp = customer -> {
            var membership = new CustomerMembership(customer, Tier.PREMIUM, now.get().plusSeconds(1));
            now.set(now.get().plusSeconds(2)); // the reply took 2 s, and Premium ended meanwhile
            return membership;
        };
        var ticking = new Clock() {
            @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(java.time.ZoneId zone) { return this; }
            @Override public Instant instant() { return now.get(); }
        };
        var seen = new AtomicReference<QuoteDiscount>();
        new QuoteService(new QuoteDirectory(DATABASES_UNDER_TEST), DATABASES_UNDER_TEST, cp, discounts,
                (db, command, route, discount) -> {
                    seen.set(discount);
                    hold(db, command, route, discount);
                }, ticking).handle(request);
        assertThat(seen.get()).isEqualTo(QuoteDiscount.STANDARD);
    }

    @Test
    void aPremiumOnARoomWithNoPackageStaysPremiumAtFullPrice() {
        premiumUntil("2027-11-27T02:00:00Z");
        discounts = (roomId, provider) -> new RoomDiscount(roomId, provider, null, BigDecimal.ZERO);

        // 2 rooms for 3 nights at 12000
        var quote = quote(new QuoteRequest("qr-001", "c-9", "platform-14", room.toString(),
                arrival, arrival.plusDays(3), 2, 2, 0));

        assertThat(quote.membership()).isEqualTo("PREMIUM");
        assertThat(quote.discountPackageId()).isNull();
        assertThat(quote.discountAmount()).isEqualTo(usd(0));
        assertThat(quote.totalAmount()).isEqualTo(quote.subtotalAmount()).isEqualTo(usd(72000));
    }

    @Test
    void noDiscountAnswerIsRetryableNeverFullPriceAndTheResendRunsTheQuoteAgain() {
        premiumUntil("2027-11-27T02:00:00Z");
        discounts = (roomId, provider) -> {
            throw new QuoteUnavailable("PP-DISCOUNT-QUOTE got no reply in time");
        };
        var reply = service(this::hold).handle(request);
        assertThat(reply.error().code()).isEqualTo("TEMPORARILY_UNAVAILABLE");
        assertThat(reply.error().retryable()).isTrue();
        assertNothingStoredAndNoWrite();
        assertThat(service(this::hold).handle(request("c-9", 1)).error().code()).isEqualTo("IDEMPOTENCY_CONFLICT");

        discounts = (roomId, provider) -> new RoomDiscount(roomId, provider, UUID.randomUUID(), BigDecimal.TEN);
        assertThat(quote(request).totalAmount()).isEqualTo(usd(10800));
    }

    @Test
    void aPriceChangedWhileTheHoldWaitsForTheRoomIsTheOneQuoted() throws Exception {
        // The connection closes before the pool, so a failure releases the lock instead of hanging.
        try (var pool = Executors.newSingleThreadExecutor(); var update = shard.getDataSource().getConnection()) {
            update.setAutoCommit(false);
            update.createStatement().executeUpdate("UPDATE room_snapshot SET price_amount = 20000");
            var quote = pool.submit(() -> quote(request));
            Awaitility.await().pollInSameThread().atMost(5, TimeUnit.SECONDS).until(() -> shard.queryForObject("""
                    SELECT EXISTS (SELECT 1 FROM pg_stat_activity WHERE cardinality(pg_blocking_pids(pid)) > 0)
                    """, Boolean.class));
            update.commit();
            assertThat(quote.get(5, TimeUnit.SECONDS).totalAmount()).isEqualTo(usd(20000));
        }
    }

    @Test
    void aSubtotalThatDoesNotFitIsAnErrorReplyAndHoldsNothing() {
        shard.update("UPDATE room_snapshot SET price_amount = ?", Long.MAX_VALUE);
        var reply = service((db, r, route, discount) -> new QuoteHoldWriter(db).hold(route.branchId(), r, discount))
                .handle(new QuoteRequest("qr-001", "c-9", "platform-14", room.toString(),
                        arrival, arrival.plusDays(2), 1, 1, 0));
        assertThat(reply.error().code()).isEqualTo("TEMPORARILY_UNAVAILABLE");
        assertNothingStoredAndNoWrite();
    }

    @Test
    void aPriceChangedDuringTheLookupsIsTheOneQuoted() {
        premiumUntil("2027-11-27T02:00:00Z");
        discounts = (roomId, provider) -> {
            shard.update("UPDATE room_snapshot SET price_amount = 20000, currency = 'EUR'");
            return new RoomDiscount(roomId, provider, UUID.randomUUID(), BigDecimal.TEN);
        };
        assertThat(quote(request).totalAmount()).isEqualTo(new Money(18000, "EUR"));
    }

    @Test
    void aProviderChangedDuringTheDiscountLookupIsRetryableAndHoldsNothing() {
        premiumUntil("2027-11-27T02:00:00Z");
        discounts = (roomId, provider) -> {
            shard.update("UPDATE room_snapshot SET provider_id = ?", UUID.randomUUID());
            return new RoomDiscount(roomId, provider, UUID.randomUUID(), BigDecimal.TEN);
        };
        var reply = service((db, r, route, discount) -> new QuoteHoldWriter(db).hold(route.branchId(), r, discount))
                .handle(request);
        assertThat(reply.error().code()).isEqualTo("TEMPORARILY_UNAVAILABLE");
        assertThat(reply.error().retryable()).isTrue();
        assertNothingStoredAndNoWrite();
    }

    @Test
    void eachNewQuoteOfTheSameCustomerAsksCpAgain() {
        service(this::hold).handle(request);
        service((db, command, route, discount) -> calls.incrementAndGet()).handle(new QuoteRequest("qr-002", "c-9",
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
    void aRoomClosedWhileCpAnswersIsNotHeld() {
        cp = customer -> {
            shard.update("UPDATE room_snapshot SET bookable = false");
            return standard.lookUp(customer);
        };
        var reply = service(this::hold).handle(request);
        assertThat(reply.error().code()).isEqualTo("ROOM_NOT_AVAILABLE");
        assertThat(reply.error().retryable()).isFalse();
        assertNothingStoredAndNoWrite();
    }

    @Test
    void moreRoomsThanGuestsNeedsNoRoomSnapshot() {
        shard.update("DELETE FROM room_snapshot");
        assertThat(service(this::hold).handle(guests(3, 1, 1)).error().code()).isEqualTo("QUANTITY_EXCEEDS_GUESTS");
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

    private static Clock at(String instant) {
        return Clock.fixed(Instant.parse(instant), ZoneOffset.UTC);
    }

    private void assertPastCheckIn(Reply<QuoteResponse> reply) {
        assertThat(reply.error().code()).isEqualTo("VALIDATION_ERROR");
        assertThat(reply.error().retryable()).isFalse();
        assertNothingStoredAndNoWrite();
    }

    /** Check-in is 10 January. New York is UTC-5 and Vietnam is UTC+7. */
    @ParameterizedTest
    @CsvSource({
        "America/New_York, 2027-01-11T04:59:59Z", // UTC is already on the 11th
        "Asia/Ho_Chi_Minh, 2027-01-09T17:00:00Z", // UTC is still on the 9th
        "Asia/Ho_Chi_Minh, 2027-01-10T16:59:59Z"
    })
    void checkInTodayAtThePropertyIsAllowed(String timezone, String now) {
        shard.update("UPDATE room_snapshot SET timezone = ?", timezone);
        clock = at(now);
        assertThat(service(this::hold).handle(request).data()).isNotNull();
    }

    @ParameterizedTest
    @CsvSource({
        "America/New_York, 2027-01-11T05:00:00Z",
        "Asia/Ho_Chi_Minh, 2027-01-10T17:00:00Z" // UTC is still on the 10th
    })
    void aCheckInBeforeTodayAtThePropertyIsAFinalErrorAndHoldsNothing(String timezone, String now) {
        shard.update("UPDATE room_snapshot SET timezone = ?", timezone);
        clock = at(now);
        assertPastCheckIn(service(this::hold).handle(request));
        assertThat(lookups.get()).isZero();
    }

    @Test
    void aStoredQuoteIsStillReturnedAfterItsCheckInDay() {
        var original = service(this::hold).handle(request);
        assertThat(original.data()).isNotNull();
        clock = at("2027-01-12T12:00:00Z");
        assertThat(service(this::hold).handle(request)).isEqualTo(original);
        assertThat(calls.get()).isOne();
    }

    @Test
    void aCheckInDayThatEndsWhileCpAnswersIsNotHeld() {
        var now = new AtomicReference<>(Instant.parse("2027-01-11T04:59:59Z"));
        clock = new Clock() {
            @Override
            public Instant instant() {
                return now.get();
            }

            @Override
            public ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }
        };
        cp = customer -> {
            now.set(Instant.parse("2027-01-11T05:00:00Z"));
            return standard.lookUp(customer);
        };
        assertPastCheckIn(service(this::hold).handle(request));
    }
}
