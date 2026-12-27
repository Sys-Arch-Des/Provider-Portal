package com.roomscanner.pp.booking.shard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.UUID;

import com.roomscanner.pp.booking.BookingDatabasesTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

/** The constraints the booking code will rely on: one active hold, unique quote request, hold nights and dispatch. */
class SchemaConstraintTest extends BookingDatabasesTestSupport {

    private static final LocalDate CHECK_IN = LocalDate.of(2027, 2, 1);
    private static final LocalDate CHECK_OUT = LocalDate.of(2027, 2, 2);

    private final JdbcTemplate shard = DATABASES_UNDER_TEST.shard(SHARD_1);
    private final JdbcTemplate directory = DATABASES_UNDER_TEST.directory();
    private UUID room;
    private UUID otherRoom;

    @BeforeEach
    void twoRoomsWithOneNightEach() {
        emptyAllTables();
        room = roomWithInventory();
        otherRoom = roomWithInventory();
    }

    @Test
    void aCustomerCanHoldTheSameStayOnlyOnce() {
        insertQuote(room, "alice", "request-1", "HELD");

        assertThatThrownBy(() -> insertQuote(room, "alice", "request-2", "HELD"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("booking_quote_one_active_hold_uq");
    }

    @Test
    void aReleasedHoldDoesNotBlockANewOne() {
        insertQuote(room, "alice", "request-1", "RELEASED");

        insertQuote(room, "alice", "request-2", "HELD");

        assertThat(shard.queryForObject("SELECT count(*) FROM booking_quote", Integer.class)).isEqualTo(2);
    }

    @Test
    void aQuoteRequestIdCanOnlyBeUsedOncePerPlatform() {
        insertQuote(room, "alice", "request-1", "HELD");

        assertThatThrownBy(() -> insertQuote(otherRoom, "bob", "request-1", "HELD"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("booking_quote_request_uq");
    }

    @Test
    void aHeldNightMustBelongToTheQuotesOwnRoom() {
        UUID quote = insertQuote(room, "alice", "request-1", "HELD");

        shard.update("INSERT INTO quote_hold_night (quote_id, stay_date, room_id, quantity) VALUES (?, ?, ?, 1)",
                quote, CHECK_IN, room);
        assertThatThrownBy(() -> shard.update(
                "INSERT INTO quote_hold_night (quote_id, stay_date, room_id, quantity) VALUES (?, ?, ?, 1)",
                quote, CHECK_OUT, otherRoom))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void aBoundCommandNeedsABranchAndAShard() {
        UUID branch = UUID.randomUUID();
        directory.update("INSERT INTO branch_shard_map (branch_id, shard_id) VALUES (?, 1)", branch);

        assertThatThrownBy(() -> insertDispatch("PP-08", "key-1", null, 1, "BOUND", null))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insertDispatch("PP-08", "key-2", branch, null, "BOUND", null))
                .isInstanceOf(DataIntegrityViolationException.class);

        insertDispatch("PP-08", "key-3", branch, 1, "BOUND", null);
        insertDispatch("PP-08", "key-4", null, null, "DIRECTORY_REJECTED", "ROOM_NOT_FOUND");
        assertThat(directory.queryForObject("SELECT count(*) FROM command_dispatch", Integer.class)).isEqualTo(2);
    }

    @Test
    void theShardListCannotBeChangedByACaller() {
        assertThatThrownBy(() -> DATABASES_UNDER_TEST.shardIds().clear())
                .isInstanceOf(UnsupportedOperationException.class);
    }

    private UUID roomWithInventory() {
        UUID id = UUID.randomUUID();
        UUID branch = UUID.randomUUID();
        shard.update("""
                INSERT INTO room_snapshot (room_id, provider_id, branch_id, name, status, bookable, quantity,
                    capacity, price_amount, currency, timezone, source_version)
                VALUES (?, ?, ?, 'Deluxe Double', 'ACTIVE', true, 2, 2, 1200000, 'VND', 'Asia/Ho_Chi_Minh', 1)
                """, id, UUID.randomUUID(), branch);
        for (LocalDate night : new LocalDate[] {CHECK_IN, CHECK_OUT}) {
            shard.update("INSERT INTO room_inventory_day (room_id, stay_date, branch_id, total_quantity) VALUES (?, ?, ?, 2)",
                    id, night, branch);
        }
        return id;
    }

    private UUID insertQuote(UUID roomId, String customer, String quoteRequestId, String holdStatus) {
        UUID quote = UUID.randomUUID();
        shard.update("""
                INSERT INTO booking_quote (quote_id, platform_code, quote_request_id, request_hash, customer_id,
                    branch_id, room_id, check_in, check_out, quantity, adults, children, membership,
                    subtotal_amount, total_amount, currency, hold_status, expires_at, provider_id)
                VALUES (?, 'CP', ?, repeat('a', 64), ?, ?, ?, ?, ?, 1, 2, 0, 'STANDARD',
                    1200000, 1200000, 'VND', ?, now() + interval '15 minutes',
                    (SELECT provider_id FROM room_snapshot WHERE room_id = ?))
                """, quote, quoteRequestId, customer, UUID.randomUUID(), roomId, CHECK_IN, CHECK_OUT, holdStatus, roomId);
        return quote;
    }

    private void insertDispatch(String type, String key, UUID branch, Integer shardId, String state, String rejection) {
        directory.update("""
                INSERT INTO command_dispatch (origin_platform_code, command_type, business_key, verified_customer_id,
                    request_hash, branch_id, shard_id, state, rejection_code)
                VALUES ('CP', ?, ?, 'alice', repeat('b', 64), ?, ?, ?, ?)
                """, type, key, branch, shardId, state, rejection);
    }
}
