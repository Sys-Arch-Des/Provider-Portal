package com.roomscanner.pp.booking.overview;

import static com.roomscanner.pp.booking.overview.OverviewFixture.book;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.roomscanner.pp.booking.BookingDatabasesTestSupport;
import com.roomscanner.pp.booking.overview.ProviderBookingViews.BranchNights;
import com.roomscanner.pp.booking.overview.ProviderBookingViews.Night;
import com.roomscanner.pp.booking.shard.ShardId;
import com.roomscanner.pp.booking.shard.ShardRouter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** "Next 14 nights" on the Rooms page (#346), on real databases. The fixture's stay is 10 to 12 January 2027. */
class RoomNightsTest extends BookingDatabasesTestSupport {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Night FREE = new Night(0, 0);

    private final ShardRouter router = new ShardRouter(DATABASES_UNDER_TEST);
    private final UUID provider = UUID.randomUUID();

    @BeforeEach
    void empty() {
        emptyAllTables();
    }

    /** The nights of 10 and 11 January are taken. The check-out day is free again. */
    @Test
    void aStayTakesItsNightsButNotTheCheckOutDay() {
        UUID branch = branchOf(SHARD_2, book(DATABASES_UNDER_TEST, SHARD_2, provider, "APPROVED", 1));

        BranchNights answer = at("2027-01-09T05:00:00Z").next(provider, branch);

        assertThat(answer.from()).isEqualTo("2027-01-09");
        assertThat(answer.rooms()).singleElement().satisfies(room -> {
            assertThat(room.nights()).hasSize(14);
            assertThat(room.nights().subList(0, 4)).containsExactly(FREE, new Night(1, 0), new Night(1, 0), FREE);
            assertThat(room.nights().subList(4, 14)).containsOnly(FREE);
        });
    }

    /** One room can have confirmed units and new requests on the same night. Ended bookings are not shown. */
    @Test
    void confirmedUnitsAndNewRequestsAreCountedApart() {
        UUID confirmed = book(DATABASES_UNDER_TEST, SHARD_1, provider, "APPROVED", 1);
        UUID branch = branchOf(SHARD_1, confirmed);
        shard(SHARD_1).update("UPDATE booking SET quantity = 2");
        for (String status : List.of("PENDING", "CANCELLED_BY_CUSTOMER", "CANCELLED_BY_PROVIDER", "COMPLETED")) {
            moveToRoomOf(confirmed, book(DATABASES_UNDER_TEST, SHARD_1, provider, status, 1));
        }

        assertThat(at("2027-01-10T05:00:00Z").next(provider, branch).rooms()).singleElement()
                .satisfies(room -> assertThat(room.nights().getFirst()).isEqualTo(new Night(2, 1)));
    }

    /** Most properties have more than one room: a booking takes only the nights of its own. */
    @Test
    void aBookingDoesNotTakeTheNightsOfAnotherRoom() {
        UUID booking = book(DATABASES_UNDER_TEST, SHARD_1, provider, "APPROVED", 1);
        UUID branch = branchOf(SHARD_1, booking);
        UUID booked = shard(SHARD_1).queryForObject("SELECT room_id FROM booking", UUID.class);
        UUID free = UUID.randomUUID();
        shard(SHARD_1).update("""
                INSERT INTO room_snapshot (room_id, provider_id, branch_id, name, status, bookable, quantity, capacity,
                    price_amount, currency, timezone, source_version)
                SELECT ?, provider_id, branch_id, 'Twin', status, bookable, quantity, capacity,
                    price_amount, currency, timezone, source_version
                FROM room_snapshot WHERE room_id = ?
                """, free, booked);

        BranchNights answer = at("2027-01-10T05:00:00Z").next(provider, branch);

        assertThat(answer.rooms()).hasSize(2)
                .anySatisfy(room -> {
                    assertThat(room.roomId()).isEqualTo(booked);
                    assertThat(room.nights().subList(0, 3)).containsExactly(new Night(1, 0), new Night(1, 0), FREE);
                })
                .anySatisfy(room -> {
                    assertThat(room.roomId()).isEqualTo(free);
                    assertThat(room.nights()).hasSize(14).containsOnly(FREE);
                });
    }

    /** 18:00 UTC is already the next day in Ho Chi Minh City, and still the same day in New York. */
    @Test
    void theFirstNightIsTodayAtTheProperty() {
        UUID branch = branchOf(SHARD_1, book(DATABASES_UNDER_TEST, SHARD_1, provider, "PENDING", 1));

        assertThat(at("2027-01-09T18:00:00Z").next(provider, branch).from()).isEqualTo("2027-01-10");

        shard(SHARD_1).update("UPDATE room_snapshot SET timezone = 'America/New_York'");
        assertThat(at("2027-01-09T18:00:00Z").next(provider, branch).from()).isEqualTo("2027-01-09");
        assertThat(at("2027-01-10T03:00:00Z").next(provider, branch).from()).isEqualTo("2027-01-09");
    }

    /** The same empty answer, so nobody can find out which branches exist. */
    @Test
    void anotherProvidersBranchAndAnUnknownOneAreEmpty() {
        UUID theirs = branchOf(SHARD_1, book(DATABASES_UNDER_TEST, SHARD_1, UUID.randomUUID(), "APPROVED", 1));

        for (UUID branch : List.of(theirs, UUID.randomUUID())) {
            assertThat(at("2027-01-09T05:00:00Z").next(provider, branch)).isEqualTo(new BranchNights(null, List.of()));
        }
    }

    @Test
    void anArchivedRoomIsLeftOut() {
        UUID branch = branchOf(SHARD_1, book(DATABASES_UNDER_TEST, SHARD_1, provider, "COMPLETED", 1));
        shard(SHARD_1).update("UPDATE room_snapshot SET status = 'ARCHIVED', bookable = false");

        assertThat(at("2027-01-09T05:00:00Z").next(provider, branch).rooms()).isEmpty();
    }

    @Test
    void theAnswerHasTheFieldsOfTheWebApp() throws Exception {
        UUID branch = branchOf(SHARD_2, book(DATABASES_UNDER_TEST, SHARD_2, provider, "PENDING", 1));
        UUID room = shard(SHARD_2).queryForObject("SELECT room_id FROM room_snapshot", UUID.class);

        MockHttpServletResponse response = call(branch.toString());

        assertThat(response.getStatus()).isEqualTo(200);
        String free = String.join(",",
                IntStream.range(0, 12).mapToObj(i -> "{\"booked\": 0, \"newRequests\": 0}").toList());
        assertThat(JSON.readTree(response.getContentAsString())).isEqualTo(JSON.readTree("""
                {"from": "2027-01-10", "rooms": [{"roomId": "%s", "nights": [
                    {"booked": 0, "newRequests": 1}, {"booked": 0, "newRequests": 1}, %s]}]}
                """.formatted(room, free)));
    }

    @Test
    void aWrongOrMissingBranchIs400AndAShardThatDoesNotAnswerIs503() throws Exception {
        assertThat(error(call("not-a-uuid"), 400)).isEqualTo("VALIDATION_ERROR");
        assertThat(error(call(null), 400)).isEqualTo("VALIDATION_ERROR");

        UUID branch = branchOf(SHARD_1, book(DATABASES_UNDER_TEST, SHARD_1, provider, "PENDING", 1));
        shard(SHARD_1).execute("ALTER TABLE booking RENAME TO booking_away");
        try {
            assertThat(error(call(branch.toString()), 503)).isEqualTo("TEMPORARILY_UNAVAILABLE");
        } finally {
            shard(SHARD_1).execute("ALTER TABLE booking_away RENAME TO booking");
        }
    }

    private RoomNightsQuery at(String now) {
        return new RoomNightsQuery(DATABASES_UNDER_TEST, router, Clock.fixed(Instant.parse(now), ZoneOffset.UTC));
    }

    private MockHttpServletResponse call(String branch) throws Exception {
        var request = get("/api/v1/bookings/nights").header("X-Provider-Id", provider);
        return MockMvcBuilders.standaloneSetup(new ProviderBookingController(
                        new ProviderBookingQuery(DATABASES_UNDER_TEST, router), at("2027-01-10T05:00:00Z"),
                        new BookingArchive(DATABASES_UNDER_TEST, router)))
                .setControllerAdvice(new OverviewExceptionHandler()).build()
                .perform(branch == null ? request : request.param("branchId", branch)).andReturn().getResponse();
    }

    private static String error(MockHttpServletResponse response, int status) throws Exception {
        assertThat(response.getStatus()).isEqualTo(status);
        return JSON.readTree(response.getContentAsString()).at("/error/code").asText();
    }

    private static UUID branchOf(ShardId id, UUID booking) {
        return shard(id).queryForObject("SELECT branch_id FROM booking WHERE booking_id = ?", UUID.class, booking);
    }

    /** Puts another booking of shard 1 in the same room. */
    private static void moveToRoomOf(UUID booking, UUID other) {
        shard(SHARD_1).update("""
                UPDATE booking o SET room_id = b.room_id, branch_id = b.branch_id
                FROM booking b WHERE b.booking_id = ? AND o.booking_id = ?
                """, booking, other);
    }

    private static JdbcTemplate shard(ShardId id) {
        return DATABASES_UNDER_TEST.shard(id);
    }
}
