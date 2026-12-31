package com.roomscanner.pp.booking.order;

import static com.roomscanner.pp.booking.order.OrderFixture.CODEC;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.roomscanner.pp.booking.BookingDatabasesTestSupport;
import com.roomscanner.pp.booking.shard.ShardId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** PP-06a (contract §4.8): one customer's bookings, on both shards, page by page. */
class BookingListTest extends BookingDatabasesTestSupport {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final LocalDate JANUARY_10 = LocalDate.of(2027, 1, 10);

    private final BookingList list = new BookingList(DATABASES_UNDER_TEST);

    @BeforeEach
    void startEmpty() {
        emptyAllTables();
    }

    // ---- what is in the list

    @Test
    void aBookingIsAnsweredAsInTheContract() throws Exception {
        UUID booking = book(SHARD_2, JANUARY_10);
        DATABASES_UNDER_TEST.shard(SHARD_2).update("""
                UPDATE booking SET status = 'APPROVED', version = 2, review_eligible_from = '2027-01-10T05:00:00Z'
                """);
        var row = DATABASES_UNDER_TEST.shard(SHARD_2).queryForMap("SELECT provider_id, branch_id, room_id FROM booking");

        assertThat(ask(request())).isEqualTo(JSON.readTree("""
                { "data": {
                  "items": [ {
                    "bookingId": "%1$s", "orderId": "o-%1$s", "platformId": "platform-14",
                    "providerId": "%2$s", "providerName": null, "branchId": "%3$s", "branchAddress": null,
                    "roomId": "%4$s", "roomName": "Double", "checkIn": "2027-01-10", "checkOut": "2027-01-12",
                    "quantity": 1, "adults": 2, "children": 0, "reservationVersion": 2, "bookingStatus": "APPROVED",
                    "totalAmount": { "amount": 12000, "currency": "USD" },
                    "payment": {
                      "paymentProvider": "PAYPAL", "cpPaymentId": "pay-%1$s", "status": "SUCCEEDED",
                      "captureReference": "cap-%1$s", "releaseReference": null, "refundReference": null,
                      "returnPayoutReference": null, "returnPayoutStatus": "NOT_REQUIRED", "payoutReference": null
                    },
                    "reviewEligibleFrom": "2027-01-10T05:00:00Z", "reviewEligibilityStatus": "ELIGIBLE",
                    "propertyTimeZone": "Asia/Ho_Chi_Minh"
                  } ],
                  "nextCursor": null
                } }
                """.formatted(booking, row.get("provider_id"), row.get("branch_id"), row.get("room_id"))));
    }

    @Test
    void onlyThisCustomersBookingsOnThisPlatformAreListed() {
        UUID onShard1 = book(SHARD_1, JANUARY_10);
        UUID onShard2 = book(SHARD_2, JANUARY_10.plusDays(1));
        book(SHARD_1, UUID.randomUUID(), "platform-14", "c-10", JANUARY_10, "PENDING");
        book(SHARD_2, UUID.randomUUID(), "platform-15", "c-9", JANUARY_10, "PENDING");

        assertThat(ids(ask(request()))).containsExactly(onShard2.toString(), onShard1.toString());
    }

    @Test
    void anUnknownCustomerGetsAnEmptyList() throws Exception {
        book(SHARD_1, JANUARY_10);
        assertThat(ask(request().put("customerId", "nobody")))
                .isEqualTo(JSON.readTree("{ \"data\": { \"items\": [], \"nextCursor\": null } }"));
    }

    @Test
    void theStatusFilterKeepsOnlyTheAskedStatuses() {
        UUID pending = book(SHARD_1, UUID.randomUUID(), "platform-14", "c-9", JANUARY_10, "PENDING");
        UUID approved = book(SHARD_2, UUID.randomUUID(), "platform-14", "c-9", JANUARY_10.plusDays(1), "APPROVED");
        UUID completed = book(SHARD_2, UUID.randomUUID(), "platform-14", "c-9", JANUARY_10.plusDays(2), "COMPLETED");

        assertThat(ids(ask(withStatuses("PENDING", "APPROVED"))))
                .containsExactly(approved.toString(), pending.toString());
        assertThat(ids(ask(withStatuses("CANCELLED_BY_CUSTOMER")))).isEmpty();
        assertThat(ids(ask(withStatuses()))) // an empty filter is no filter
                .containsExactly(completed.toString(), approved.toString(), pending.toString());
    }

    // ---- pages

    /** Same check-in day on both shards, with IDs on both sides of the sign bit, where Java and PostgreSQL disagree. */
    @Test
    void pagesNeverRepeatOrSkipABooking() {
        List<String> expected = new ArrayList<>();
        for (int day = 2; day >= 0; day--) {
            int number = 0;
            for (String start : List.of("00000000", "7fffffff", "80000000", "ffffffff")) {
                UUID id = UUID.fromString(start + "-0000-4000-8000-00000000000" + day);
                book(number++ % 2 == 0 ? SHARD_1 : SHARD_2, id, "platform-14", "c-9", JANUARY_10.plusDays(day), "PENDING");
                expected.add(id.toString());
            }
        }
        for (int limit : new int[] {1, 2, 3, 5, 11, 12, 50}) {
            assertThat(allPages(request().put("limit", limit), limit)).as("limit %d", limit).isEqualTo(expected);
        }
    }

    /** The other shard adds nothing here, so this one alone must show that more follows. */
    @Test
    void bookingsOnOneShardAreAllListedToo() {
        List<String> expected = new ArrayList<>();
        for (int day = 4; day >= 0; day--) {
            expected.add(book(SHARD_1, JANUARY_10.plusDays(day)).toString());
        }
        assertThat(allPages(request().put("limit", 2), 2)).isEqualTo(expected);
    }

    @Test
    void aBookingMadeBetweenTwoPagesDoesNotShiftTheRest() {
        UUID first = book(SHARD_1, JANUARY_10.plusDays(3));
        UUID second = book(SHARD_2, JANUARY_10.plusDays(2));
        UUID third = book(SHARD_1, JANUARY_10);
        var page = ask(request().put("limit", 1));
        assertThat(ids(page)).containsExactly(first.toString());

        book(SHARD_2, JANUARY_10.plusDays(9)); // it belongs before the first page
        assertThat(ids(ask(request().put("cursor", cursor(page))))).containsExactly(second.toString(), third.toString());
    }

    @Test
    void aPageHasTenBookingsWhenNoLimitIsAsked() {
        for (int i = 0; i < 11; i++) {
            book(i % 2 == 0 ? SHARD_1 : SHARD_2, JANUARY_10.plusDays(i));
        }
        assertThat(ids(ask(request()))).hasSize(10);
        assertThat(cursor(ask(request()))).isNotNull();
        assertThat(ids(ask(request().putNull("limit").putNull("cursor").putNull("statuses")))).hasSize(10);
    }

    // ---- what is refused

    @Test
    void aCursorIsRefusedForAnotherList() {
        book(SHARD_1, JANUARY_10);
        book(SHARD_2, JANUARY_10);
        String cursor = cursor(ask(request().put("limit", 1)));

        assertThat(errorCode(request().put("cursor", cursor).put("customerId", "c-10"))).isEqualTo("VALIDATION_ERROR");
        assertThat(errorCode(request().put("cursor", cursor).put("platformId", "platform-15"))).isEqualTo("VALIDATION_ERROR");
        assertThat(errorCode(withStatuses("PENDING").put("cursor", cursor))).isEqualTo("VALIDATION_ERROR");
        // the page size is not a filter
        assertThat(ids(ask(request().put("cursor", cursor).put("limit", 5)))).hasSize(1);
    }

    @Test
    void aCursorThatWasChangedIsRefused() {
        book(SHARD_1, JANUARY_10);
        book(SHARD_2, JANUARY_10);
        String text = new String(Base64.getUrlDecoder().decode(cursor(ask(request().put("limit", 1)))), StandardCharsets.UTF_8);
        for (String changed : List.of(text.replace("2027-01-10", "2027-13-10"), text.replace("2027-01-10", "+999999-01-10"),
                text.substring(0, text.lastIndexOf(' ') + 1) + "not-an-id", text.substring(0, text.lastIndexOf(' ')))) {
            String cursor = Base64.getUrlEncoder().encodeToString(changed.getBytes(StandardCharsets.UTF_8));
            assertThat(errorCode(request().put("cursor", cursor))).as(changed).isEqualTo("VALIDATION_ERROR");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{}",
            "{\"platformId\": \"platform-14\"}",
            "{\"platformId\": \"platform-14\", \"customerId\": 9}",
            "{\"platformId\": \" \", \"customerId\": \"c-9\"}",
            "{\"platformId\": \"platform-14\", \"customerId\": \"c-9\", \"limit\": 0}",
            "{\"platformId\": \"platform-14\", \"customerId\": \"c-9\", \"limit\": 51}",
            "{\"platformId\": \"platform-14\", \"customerId\": \"c-9\", \"limit\": 1.5}",
            "{\"platformId\": \"platform-14\", \"customerId\": \"c-9\", \"limit\": \"10\"}",
            "{\"platformId\": \"platform-14\", \"customerId\": \"c-9\", \"statuses\": \"PENDING\"}",
            "{\"platformId\": \"platform-14\", \"customerId\": \"c-9\", \"statuses\": [\"REJECTED\"]}",
            "{\"platformId\": \"platform-14\", \"customerId\": \"c-9\", \"statuses\": [null]}",
            "{\"platformId\": \"platform-14\", \"customerId\": \"c-9\", \"cursor\": \"\"}",
            "{\"platformId\": \"platform-14\", \"customerId\": \"c-9\", \"cursor\": 5}",
            "{\"platformId\": \"platform-14\", \"customerId\": \"c-9\", \"cursor\": \"not a cursor\"}"})
    void aRequestThatBreaksTheContractIsRefused(String json) throws Exception {
        var reply = list.handlePayload(JSON.readTree(json));
        assertThat(reply.data()).isNull();
        assertThat(reply.error().code()).isEqualTo("VALIDATION_ERROR");
        assertThat(reply.error().retryable()).isFalse();
    }

    /** Never a list without the bookings of the broken shard. */
    @Test
    void aShardThatCannotAnswerFailsTheWholeList() {
        book(SHARD_1, JANUARY_10);
        var broken = DATABASES_UNDER_TEST.shard(SHARD_2);
        broken.execute("ALTER TABLE booking RENAME TO booking_away");
        try {
            assertThat(errorCode(request())).isEqualTo("TEMPORARILY_UNAVAILABLE");
        } finally {
            broken.execute("ALTER TABLE booking_away RENAME TO booking");
        }
        assertThat(ids(ask(request()))).hasSize(1);
    }

    @Test
    void aBookingWithoutItsPaymentIsAnErrorAndIsNotLeftOut() {
        book(SHARD_1, JANUARY_10);
        DATABASES_UNDER_TEST.shard(SHARD_1).update("DELETE FROM payment");
        assertThat(errorCode(request())).isEqualTo("TEMPORARILY_UNAVAILABLE");
    }

    // ---- helpers

    private static ObjectNode request() {
        return JSON.createObjectNode().put("platformId", "platform-14").put("customerId", "c-9");
    }

    private static ObjectNode withStatuses(String... statuses) {
        ObjectNode request = request();
        var filter = request.putArray("statuses");
        List.of(statuses).forEach(filter::add);
        return request;
    }

    /** The reply payload as CP reads it from Kafka. */
    private JsonNode ask(ObjectNode request) {
        var asked = CODEC.decode(OrderFixture.REQUEST);
        return CODEC.decode(CODEC.encode(asked.reply("booking.list.response", list.handlePayload(request)))).payload();
    }

    private List<String> allPages(ObjectNode request, int limit) {
        List<String> found = new ArrayList<>();
        String cursor = null;
        do {
            var page = ask(request.put("cursor", cursor));
            assertThat(ids(page)).hasSizeBetween(1, limit);
            found.addAll(ids(page));
            assertThat(found).doesNotHaveDuplicates(); // or a page that repeats would never end
            cursor = cursor(page);
        } while (cursor != null);
        return found;
    }

    private String errorCode(ObjectNode request) {
        return ask(request).at("/error/code").asText();
    }

    private static List<String> ids(JsonNode reply) {
        assertThat(reply.has("data")).as("%s", reply).isTrue();
        List<String> ids = new ArrayList<>();
        reply.at("/data/items").forEach(item -> ids.add(item.get("bookingId").asText()));
        return ids;
    }

    private static String cursor(JsonNode reply) {
        return reply.at("/data/nextCursor").textValue();
    }

    private static UUID book(ShardId shard, LocalDate checkIn) {
        return book(shard, UUID.randomUUID(), "platform-14", "c-9", checkIn, "PENDING");
    }

    /** A paid booking for two nights, as PP-04 leaves it. */
    private static UUID book(ShardId id, UUID booking, String platform, String customer, LocalDate checkIn, String status) {
        var shard = DATABASES_UNDER_TEST.shard(id);
        UUID quote = UUID.randomUUID();
        UUID provider = UUID.randomUUID();
        UUID branch = UUID.randomUUID();
        UUID room = UUID.randomUUID();
        String order = "o-" + booking;
        shard.update("""
                INSERT INTO room_snapshot (room_id, provider_id, branch_id, name, status, bookable, quantity, capacity,
                    price_amount, currency, timezone, source_version)
                VALUES (?, ?, ?, 'Double', 'ACTIVE', true, 3, 2, 6000, 'USD', 'Asia/Ho_Chi_Minh', 1)
                """, room, provider, branch);
        shard.update("""
                INSERT INTO booking_quote (quote_id, platform_code, quote_request_id, request_hash, customer_id,
                    provider_id, branch_id, room_id, check_in, check_out, quantity, adults, children, membership,
                    subtotal_amount, discount_amount, total_amount, currency, hold_status, expires_at, used_by_order_id)
                VALUES (?, ?, ?, repeat('a', 64), ?, ?, ?, ?, ?, ?, 1, 2, 0, 'PREMIUM', 12000, 0, 12000, 'USD',
                    'CONVERTED', now(), ?)
                """, quote, platform, "qr-" + quote, customer, provider, branch, room, checkIn, checkIn.plusDays(2), order);
        shard.update("""
                INSERT INTO booking (booking_id, platform_code, order_id, quote_id, provider_id, branch_id, room_id,
                    room_name, customer_id, membership, check_in, check_out, quantity, adults, children, total_amount,
                    currency, status, property_timezone)
                VALUES (?, ?, ?, ?, ?, ?, ?, 'Double', ?, 'PREMIUM', ?, ?, 1, 2, 0, 12000, 'USD', ?, 'Asia/Ho_Chi_Minh')
                """, booking, platform, order, quote, provider, branch, room, customer, checkIn, checkIn.plusDays(2), status);
        shard.update("""
                INSERT INTO order_decision (platform_code, order_id, customer_id, requested_quote_id, quote_id, branch_id,
                    request_hash, decision, booking_id)
                VALUES (?, ?, ?, ?, ?, ?, repeat('b', 64), 'ACCEPTED', ?)
                """, platform, order, customer, quote.toString(), quote, branch, booking);
        shard.update("""
                INSERT INTO payment (payment_id, platform_code, order_id, booking_id, cp_payment_id, payment_provider,
                    status, base_amount, base_currency, gateway_amount, gateway_currency, capture_reference, paid_at)
                VALUES (?, ?, ?, ?, ?, 'PAYPAL', 'SUCCEEDED', 12000, 'USD', 12000, 'USD', ?, now())
                """, UUID.randomUUID(), platform, order, booking, "pay-" + booking, "cap-" + booking);
        return booking;
    }
}
