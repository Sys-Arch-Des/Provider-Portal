package com.roomscanner.pp.booking.room;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;

import com.roomscanner.pp.booking.BookingDatabasesTestSupport;
import com.roomscanner.pp.booking.shard.ShardRouter;
import com.roomscanner.pp.booking.shard.UnknownRoomException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

/** What stops a room from being archived, and how it is closed and opened again. */
class RoomArchiveCheckTest extends BookingDatabasesTestSupport {

    private static final String ZONE = "Asia/Ho_Chi_Minh";

    private final ShardRouter router = new ShardRouter(DATABASES_UNDER_TEST);
    private final RoomSnapshotProjector projector = new RoomSnapshotProjector(DATABASES_UNDER_TEST, router);
    private final RoomArchiveCheck check = new RoomArchiveCheck(DATABASES_UNDER_TEST, router);
    private final JdbcTemplate shard = DATABASES_UNDER_TEST.shard(SHARD_1);
    private final UUID room = UUID.randomUUID();
    private final UUID branch = UUID.randomUUID();
    private final UUID provider = UUID.randomUUID();
    private final LocalDate today = LocalDate.now(ZoneId.of(ZONE));

    @BeforeEach
    void aRoomAtVersionThree() {
        emptyAllTables();
        projector.apply(version(3, "ACTIVE")); // the first branch goes to shard 1
    }

    @Test
    void aFreeRoomIsClosedForNewQuotes() {
        assertThat(check.closeIfFree(room, 3)).isEqualTo(new RoomArchiveCheck.Result(room, 3, true, 0, 0));
        assertThat(bookable()).isFalse();
        // The Room Service may ask twice.
        assertThat(check.closeIfFree(room, 3).closed()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "APPROVED"})
    void aBookingThatHasNotEndedKeepsTheRoomOpen(String status) {
        booking(room, status, today.plusDays(5), today.plusDays(7));

        assertThat(check.closeIfFree(room, 3)).isEqualTo(new RoomArchiveCheck.Result(room, 3, false, 1, 0));
        assertThat(bookable()).isTrue();
    }

    @ParameterizedTest
    @CsvSource({"CANCELLED_BY_CUSTOMER, 5", "CANCELLED_BY_PROVIDER, 5", "COMPLETED, 0", "APPROVED, -1", "PENDING, -1"})
    void aCancelledOrEndedBookingDoesNotCount(String status, int checkOut) {
        booking(room, status, today.plusDays(checkOut - 2), today.plusDays(checkOut));

        assertThat(check.closeIfFree(room, 3).closed()).isTrue();
    }

    @Test
    void theCheckOutDayAtThePropertyStillCounts() {
        booking(room, "APPROVED", today.minusDays(2), today);

        assertThat(check.closeIfFree(room, 3).activeBookings()).isEqualTo(1);
    }

    /** At any moment one of these zones has another date than UTC, so counting with the UTC date gives 0 or 2 here. */
    @Test
    void theDateIsTheOneAtThePropertyAndNotInUtc() {
        String zone = LocalTime.now(ZoneOffset.UTC).getHour() < 11 ? "Etc/GMT+12" : "Pacific/Kiritimati";
        LocalDate there = LocalDate.now(ZoneId.of(zone));
        assertThat(there).isNotEqualTo(LocalDate.now(ZoneOffset.UTC));
        booking(room, "APPROVED", there.minusDays(3), there.minusDays(1), zone);
        booking(room, "APPROVED", there.minusDays(1), there, zone);

        assertThat(check.closeIfFree(room, 3).activeBookings()).isEqualTo(1);
    }

    @Test
    void aHoldCountsUntilItIsReallyReleased() {
        // Over its time, but the expiry job has not freed it: only that job or an order may decide about it.
        UUID quote = quote(room, "HELD", today.plusDays(5), today.plusDays(7));
        shard.update("UPDATE booking_quote SET expires_at = now() - interval '1 second'");

        assertThat(check.closeIfFree(room, 3)).isEqualTo(new RoomArchiveCheck.Result(room, 3, false, 0, 1));

        shard.update("UPDATE booking_quote SET hold_status = 'EXPIRED' WHERE quote_id = ?", quote);
        assertThat(check.closeIfFree(room, 3).closed()).isTrue();
    }

    @Test
    void anotherRoomsBookingDoesNotCount() {
        UUID other = UUID.randomUUID();
        projector.apply(event(other, 1, "ACTIVE"));
        booking(other, "APPROVED", today, today.plusDays(1));

        assertThat(check.closeIfFree(room, 3).closed()).isTrue();
        assertThat(shard.queryForObject("SELECT bookable FROM room_snapshot WHERE room_id = ?", Boolean.class, other))
                .isTrue();
    }

    @ParameterizedTest
    @ValueSource(longs = {2, 4})
    void anotherVersionIsNoAnswer(long asked) {
        assertThatThrownBy(() -> check.closeIfFree(room, asked)).isInstanceOf(TransientDataAccessException.class);
        assertThat(bookable()).isTrue();
    }

    @Test
    void anUnknownRoomIsNoAnswer() {
        assertThatThrownBy(() -> check.closeIfFree(UUID.randomUUID(), 1)).isInstanceOf(UnknownRoomException.class);
    }

    @Test
    void aRepeatedEventKeepsTheRoomClosedAndTheNextVersionOpensIt() {
        check.closeIfFree(room, 3);

        projector.apply(version(3, "ACTIVE"));
        projector.apply(version(2, "ACTIVE"));
        assertThat(bookable()).isFalse();

        projector.apply(version(4, "ACTIVE"));
        assertThat(bookable()).isTrue();
        // A late copy of the old question must not close it again.
        assertThatThrownBy(() -> check.closeIfFree(room, 3)).isInstanceOf(TransientDataAccessException.class);
        assertThat(bookable()).isTrue();
    }

    @Test
    void anArchivedRoomStaysClosedAndItsBookingKeepsTheName() {
        booking(room, "COMPLETED", today.minusDays(9), today.minusDays(7));
        check.closeIfFree(room, 3);

        projector.apply(version(4, "ARCHIVED"));

        assertThat(bookable()).isFalse();
        assertThat(shard.queryForObject("SELECT room_name FROM booking WHERE room_id = ?", String.class, room))
                .isEqualTo("Double");
    }

    private boolean bookable() {
        return shard.queryForObject("SELECT bookable FROM room_snapshot WHERE room_id = ?", Boolean.class, room);
    }

    private RoomUpserted version(long version, String status) {
        return event(room, version, status);
    }

    private RoomUpserted event(UUID id, long version, String status) {
        return new RoomUpserted(id, provider, branch, "Double", status, true, null, null, 3, 2,
                new RoomUpserted.Money(6000L, "USD"), ZONE, version);
    }

    private UUID quote(UUID roomId, String hold, LocalDate checkIn, LocalDate checkOut) {
        UUID quote = UUID.randomUUID();
        shard.update("""
                INSERT INTO booking_quote (quote_id, platform_code, quote_request_id, request_hash, customer_id,
                    provider_id, branch_id, room_id, check_in, check_out, quantity, adults, children, membership,
                    subtotal_amount, total_amount, currency, hold_status, expires_at)
                VALUES (?, 'platform-14', ?, repeat('a', 64), 'c-9', ?, ?, ?, ?, ?, 1, 2, 0, 'STANDARD', 12000, 12000,
                    'USD', ?, now() + interval '10 minutes')
                """, quote, "qr-" + quote, provider, branch, roomId, checkIn, checkOut, hold);
        return quote;
    }

    private void booking(UUID roomId, String status, LocalDate checkIn, LocalDate checkOut) {
        booking(roomId, status, checkIn, checkOut, ZONE);
    }

    private void booking(UUID roomId, String status, LocalDate checkIn, LocalDate checkOut, String zone) {
        UUID quote = quote(roomId, "CONVERTED", checkIn, checkOut);
        shard.update("""
                INSERT INTO booking (booking_id, platform_code, order_id, quote_id, provider_id, branch_id, room_id,
                    room_name, customer_id, membership, check_in, check_out, quantity, adults, children, total_amount,
                    currency, status, property_timezone)
                VALUES (?, 'platform-14', ?, ?, ?, ?, ?, 'Double', 'c-9', 'STANDARD', ?, ?, 1, 2, 0, 12000, 'USD', ?, ?)
                """, UUID.randomUUID(), "o-" + quote, quote, provider, branch, roomId, checkIn, checkOut, status, zone);
    }
}
