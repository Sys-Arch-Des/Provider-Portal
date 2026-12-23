package com.roomscanner.pp.booking.order;

import static com.roomscanner.pp.booking.order.OrderFixture.CODEC;
import static com.roomscanner.pp.booking.order.OrderFixture.payload;
import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.roomscanner.pp.booking.BookingDatabasesTestSupport;
import com.roomscanner.pp.booking.order.OrderDirectory.Bound;
import com.roomscanner.pp.booking.quote.HoldExpiry;
import com.roomscanner.pp.booking.shard.ShardRouter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.jdbc.core.JdbcTemplate;

/** The contract §4.5 example order against a held quote on shard 2. */
class OrderServiceTest extends BookingDatabasesTestSupport {
    private static final LocalDate ARRIVAL = LocalDate.of(2027, 1, 10);
    private static final UUID DISCOUNT_PACKAGE = UUID.randomUUID();
    private final JdbcTemplate shard = DATABASES_UNDER_TEST.shard(SHARD_2);
    private final UUID quote = UUID.randomUUID();
    private final UUID room = UUID.randomUUID();
    private final UUID branch = UUID.randomUUID();
    private final UUID provider = UUID.randomUUID();
    private final AtomicInteger accepted = new AtomicInteger();
    private final OrderService service = service(this::accept);

    @BeforeEach
    void seedAHeldQuote() {
        emptyAllTables();
        var directory = DATABASES_UNDER_TEST.directory();
        directory.update("INSERT INTO branch_shard_map (branch_id, shard_id) VALUES (?, 2)", branch);
        shard.update("""
                INSERT INTO room_snapshot (room_id, provider_id, branch_id, name, status, bookable, quantity, capacity,
                    price_amount, currency, timezone, source_version)
                VALUES (?, ?, ?, 'Double', 'ACTIVE', true, 3, 2, 6667, 'USD', 'Asia/Ho_Chi_Minh', 1)
                """, room, provider, branch);
        for (int night = 0; night < 2; night++) {
            shard.update("""
                    INSERT INTO room_inventory_day (room_id, stay_date, branch_id, total_quantity) VALUES (?, ?, ?, 3)
                    """, room, ARRIVAL.plusDays(night), branch);
        }
        addQuote(quote, "qr-001", "c-9");
    }

    private void addQuote(UUID id, String quoteRequestId, String customer) {
        DATABASES_UNDER_TEST.directory().update("""
                INSERT INTO booking_locator (ref_type, ref_value, branch_id, shard_id) VALUES ('QUOTE', ?, ?, 2)
                """, id, branch);
        shard.update("""
                INSERT INTO booking_quote (quote_id, platform_code, quote_request_id, request_hash, customer_id,
                    provider_id, branch_id, room_id, check_in, check_out, quantity, adults, children, membership,
                    subtotal_amount, discount_amount, total_amount, currency, hold_status, expires_at)
                VALUES (?, 'platform-14', ?, repeat('a', 64), ?, ?, ?, ?, ?, ?, 1, 2, 0, 'PREMIUM',
                    13334, 1334, 12000, 'USD', 'HELD', now() + interval '10 minutes')
                """, id, quoteRequestId, customer, provider, branch, room, ARRIVAL, ARRIVAL.plusDays(2));
        for (int night = 0; night < 2; night++) {
            shard.update("INSERT INTO quote_hold_night (quote_id, stay_date, room_id, quantity) VALUES (?, ?, ?, 1)",
                    id, ARRIVAL.plusDays(night), room);
        }
        shard.update("UPDATE room_inventory_day SET held_quantity = held_quantity + 1");
    }

    private static OrderService service(OrderService.BookingWriter writer) {
        return new OrderService(new OrderDirectory(DATABASES_UNDER_TEST), DATABASES_UNDER_TEST,
                new HoldExpiry(DATABASES_UNDER_TEST), writer);
    }

    private void accept(JdbcTemplate db, OrderRequest order, Bound route) {
        accepted.incrementAndGet();
        new ReservationWriter().accept(db, order, route);
    }

    private ObjectNode order() {
        return payload().put("quoteId", quote.toString()).put("roomId", room.toString())
                .put("branchId", branch.toString()).put("providerId", provider.toString());
    }

    /** The reply payload as CP reads it from Kafka. */
    private JsonNode send(OrderService to, ObjectNode order) {
        var request = CODEC.decode(OrderFixture.REQUEST);
        return CODEC.decode(CODEC.encode(request.reply("booking.create.response", to.handlePayload(CODEC, order)))).payload();
    }

    private JsonNode send(ObjectNode order) {
        return send(service, order);
    }

    @Test
    void anAcceptedOrderIsAnsweredAsInTheContract() throws Exception {
        var reply = send(order());
        UUID booking = shard.queryForObject("SELECT booking_id FROM booking", UUID.class);
        assertThat(reply).isEqualTo(new ObjectMapper().readTree("""
                { "data": {
                  "orderId": "o-1", "orderDecision": "ACCEPTED", "bookingId": "%s",
                  "platformId": "platform-14", "providerId": "%s", "branchId": "%s",
                  "bookingStatus": "PENDING", "reservationVersion": 1,
                  "checkIn": "2027-01-10", "checkOut": "2027-01-12",
                  "reviewEligibleFrom": null, "reviewEligibilityStatus": "NOT_ELIGIBLE",
                  "propertyTimeZone": "Asia/Ho_Chi_Minh",
                  "payment": {
                    "paymentProvider": "PAYPAL", "cpPaymentId": "pay-1", "status": "SUCCEEDED",
                    "captureReference": "PAYPAL-CAPTURE-ID-1", "releaseReference": null, "refundReference": null,
                    "returnPayoutReference": null, "returnPayoutStatus": "NOT_REQUIRED", "payoutReference": null
                  },
                  "error": null
                } }
                """.formatted(booking, provider, branch)));
    }

    @Test
    void aResendAfterTheQuoteExpiredIsStillAccepted() {
        var first = send(order());
        shard.update("UPDATE booking_quote SET expires_at = now() - interval '1 day'");
        assertThat(send(service(this::accept), order())).isEqualTo(first);
        assertThat(accepted.get()).isOne();
    }

    @Test
    void aLateResendReturnsTheBookingWithItsCurrentStatusAndVersion() {
        send(order());
        shard.update("UPDATE booking SET status = 'APPROVED', version = 2, review_eligible_from = '2027-01-09T17:00:00Z'");
        var data = send(order()).get("data");
        assertThat(data.get("orderDecision").asText()).isEqualTo("ACCEPTED");
        assertThat(data.get("bookingStatus").asText()).isEqualTo("APPROVED");
        assertThat(data.get("reservationVersion").asInt()).isEqualTo(2);
        assertThat(data.get("reviewEligibilityStatus").asText()).isEqualTo("ELIGIBLE");
        assertThat(data.get("reviewEligibleFrom").asText()).isEqualTo("2027-01-09T17:00:00Z");
    }

    @Test
    void anEscrowPaymentIsAcceptedAsHeld() {
        var data = send(order().put("paymentStatus", "CAPTURED_HELD")).get("data");
        assertThat(data.at("/payment/status").asText()).isEqualTo("CAPTURED_HELD");
    }

    @Test
    void aVnpayPaymentInAnotherGatewayCurrencyIsAccepted() {
        var order = order().put("paymentProvider", "VNPAY").put("fxQuoteId", "fx-1").put("fxRate", 25000.5);
        order.putObject("gatewayAmount").put("amount", 3000060).put("currency", "VND");
        assertThat(send(order).at("/data/orderDecision").asText()).isEqualTo("ACCEPTED");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            "customerId      | `\"c-10\"`                               | QUOTE_MISMATCH",
            "platformId      | `\"platform-15\"`                        | QUOTE_MISMATCH",
            "quoteRequestId  | `\"qr-002\"`                             | QUOTE_MISMATCH",
            "roomId          | `\"r-3\"`                                | QUOTE_MISMATCH",
            "branchId        | `\"br-1\"`                               | QUOTE_MISMATCH",
            "providerId      | `\"p-1\"`                                | QUOTE_MISMATCH",
            "checkIn         | `\"2027-01-11\"`                         | QUOTE_MISMATCH",
            "checkOut        | `\"2027-01-13\"`                         | QUOTE_MISMATCH",
            "quantity        | 2                                        | QUOTE_MISMATCH",
            "adults          | 1                                        | QUOTE_MISMATCH",
            "children        | 1                                        | QUOTE_MISMATCH",
            "membership      | `\"STANDARD\"`                           | QUOTE_MISMATCH",
            "totalAmount     | `{\"amount\": 11999, \"currency\": \"USD\"}` | PAYMENT_MISMATCH",
            "totalAmount     | `{\"amount\": 12000, \"currency\": \"VND\"}` | PAYMENT_MISMATCH",
            "baseAmount      | `{\"amount\": 12001, \"currency\": \"USD\"}` | PAYMENT_MISMATCH",
            "baseAmount      | `{\"amount\": 12000, \"currency\": \"EUR\"}` | PAYMENT_MISMATCH",
            "gatewayAmount   | `{\"amount\": -1, \"currency\": \"USD\"}`    | PAYMENT_MISMATCH",
            "gatewayAmount   | `{\"amount\": 12000, \"currency\": \"dollar\"}` | PAYMENT_MISMATCH",
            "paymentStatus   | `\"REFUNDED\"`                           | PAYMENT_MISMATCH",
            "paymentStatus   | `\"UNKNOWN_REQUIRES_RECONCILIATION\"`    | PAYMENT_MISMATCH",
            "paymentProvider | `\"CASH\"`                               | PAYMENT_MISMATCH",
            "fxRate          | 10000000000                              | PAYMENT_MISMATCH"})
    void aMismatchIsStoredOnceAndLeavesTheHoldAlone(String field, String json, String code) throws Exception {
        ObjectNode wrong = order().set(field, new ObjectMapper().readTree(json));
        assertRejected(wrong, code);
        assertThat(holdStatus()).isEqualTo("HELD");
        assertThat(heldPerNight()).containsExactly(1, 1);
    }

    @Test
    void theOwnerCanStillPayAfterSomeoneElsesWrongOrder() {
        assertRejected(order().put("orderId", "o-other").put("customerId", "c-10"), "QUOTE_MISMATCH");
        assertThat(send(order()).at("/data/orderDecision").asText()).isEqualTo("ACCEPTED");
    }

    @ParameterizedTest
    @CsvSource({"EXPIRED, QUOTE_EXPIRED", "RELEASED, QUOTE_EXPIRED", "CONVERTED, QUOTE_ALREADY_USED"})
    void aQuoteThatIsNoLongerHeldIsRejected(String state, String code) {
        shard.update("UPDATE booking_quote SET hold_status = ?", state);
        assertRejected(order(), code);
        assertThat(holdStatus()).isEqualTo(state);
        assertThat(heldPerNight()).containsExactly(1, 1);
    }

    @Test
    void aLatePaymentExpiresTheHoldAndFreesItsNightsOnce() {
        shard.update("UPDATE booking_quote SET expires_at = now() - interval '1 second'");
        assertRejected(order(), "QUOTE_EXPIRED");
        assertThat(holdStatus()).isEqualTo("EXPIRED");
        assertThat(heldPerNight()).containsExactly(0, 0);
    }

    @ParameterizedTest
    @CsvSource({"pay-1, OTHER-CAPTURE", "pay-2, PAYPAL-CAPTURE-ID-1"})
    void onePaymentCannotPayForTwoOrdersEvenWhenTheSecondQuoteExpired(String payment, String capture) {
        send(order());
        UUID second = UUID.randomUUID();
        addQuote(second, "qr-002", "c-9");
        shard.update("UPDATE booking_quote SET expires_at = now() - interval '1 second' WHERE quote_id = ?", second);
        var reuse = order().put("orderId", "o-2").put("quoteId", second.toString()).put("quoteRequestId", "qr-002")
                .put("cpPaymentId", payment).put("captureReference", capture);
        assertThat(send(reuse).at("/data/error/code").asText()).isEqualTo("CAPTURE_ALREADY_USED");
        assertThat(accepted.get()).isOne();
    }

    @Test
    void anUnknownQuoteIsADecisionWithoutAShard() {
        assertThat(send(payload())).isEqualTo(rejection("QUOTE_NOT_FOUND"));
        assertThat(send(payload())).isEqualTo(rejection("QUOTE_NOT_FOUND"));
        assertThat(decisions()).isZero();
    }

    @Test
    void changedContentIsAnErrorAndTheFirstDecisionStays() {
        var first = send(order());
        var conflict = send(order().put("captureReference", "other"));
        assertThat(conflict.has("data")).isFalse();
        assertThat(conflict.at("/error/code").asText()).isEqualTo("IDEMPOTENCY_CONFLICT");
        assertThat(conflict.at("/error/retryable").asBoolean(true)).isFalse();
        assertThat(send(order())).isEqualTo(first);
        assertThat(accepted.get()).isOne();
        assertThat(decisions()).isOne();
    }

    @Test
    void anUnreadableMessageDoesNotUseUpTheOrder() {
        var unreadable = order();
        unreadable.remove("cpPaymentId");
        assertThat(send(unreadable).at("/error/code").asText()).isEqualTo("VALIDATION_ERROR");
        assertThat(send(order()).at("/data/orderDecision").asText()).isEqualTo("ACCEPTED");
    }

    @Test
    void aFailedWriteLeavesNoDecisionAndTheResendIsAccepted() {
        var failed = send(service((db, order, route) -> {
            accept(db, order, route);
            throw new TransientDataAccessResourceException("outage");
        }), order());
        assertThat(failed.at("/error/code").asText()).isEqualTo("TEMPORARILY_UNAVAILABLE");
        assertThat(failed.at("/error/retryable").asBoolean()).isTrue();
        assertThat(decisions()).isZero();
        assertThat(holdStatus()).isEqualTo("HELD");
        assertThat(heldPerNight()).containsExactly(1, 1);
        assertThat(reservedPerNight()).containsExactly(0, 0);
        for (String table : List.of("booking", "payment", "booking_status_history")) {
            assertThat(count(table)).as(table).isZero();
        }
        assertThat(send(order()).at("/data/orderDecision").asText()).isEqualTo("ACCEPTED");
    }

    @Test
    void aDirectoryOutageIsNeverARejection() {
        var directory = DATABASES_UNDER_TEST.directory();
        directory.execute("ALTER TABLE command_dispatch RENAME TO command_dispatch_away");
        try {
            var failed = send(order());
            assertThat(failed.has("data")).isFalse();
            assertThat(failed.at("/error/code").asText()).isEqualTo("TEMPORARILY_UNAVAILABLE");
        } finally {
            directory.execute("ALTER TABLE command_dispatch_away RENAME TO command_dispatch");
        }
        assertThat(send(order()).at("/data/orderDecision").asText()).isEqualTo("ACCEPTED");
    }

    @Test
    void aShardWithoutTheQuoteIsNeverARejection() {
        shard.update("DELETE FROM quote_hold_night");
        shard.update("DELETE FROM booking_quote");
        assertThat(send(order()).at("/error/code").asText()).isEqualTo("TEMPORARILY_UNAVAILABLE");
        assertThat(decisions()).isZero();
    }

    @Test
    void twoInstancesDecideOneOrderOnce() throws Exception {
        var replies = together(() -> send(service(this::accept), order()), () -> send(service(this::accept), order()));
        assertThat(replies.get(0)).isEqualTo(replies.get(1));
        assertThat(replies.get(0).at("/data/orderDecision").asText()).isEqualTo("ACCEPTED");
        assertThat(accepted.get()).isOne();
        assertThat(decisions()).isOne();
    }

    @Test
    void twoOrdersForOneQuoteHaveOneWinner() throws Exception {
        var other = order().put("orderId", "o-2").put("cpPaymentId", "pay-2").put("captureReference", "capture-2");
        var replies = together(() -> send(order()), () -> send(service(this::accept), other));
        assertThat(replies).extracting(reply -> reply.at("/data/orderDecision").asText())
                .containsExactlyInAnyOrder("ACCEPTED", "REJECTED");
        assertThat(replies).extracting(reply -> reply.at("/data/error/code").asText()).contains("QUOTE_ALREADY_USED");
        assertThat(accepted.get()).isOne();
    }

    @Test
    void onePaymentForTwoQuotesAtTheSameTimeMakesOneBooking() throws Exception {
        UUID second = UUID.randomUUID();
        addQuote(second, "qr-002", "c-10");
        var other = order().put("orderId", "o-2").put("quoteId", second.toString()).put("quoteRequestId", "qr-002")
                .put("customerId", "c-10");
        var replies = together(() -> send(order()), () -> send(service(this::accept), other));
        assertThat(replies).filteredOn(reply -> reply.at("/data/orderDecision").asText().equals("ACCEPTED")).hasSize(1);
        // The loser is told either at once or after the unique columns stopped it and CP asked again.
        var loser = replies.get(0).at("/data/orderDecision").asText().equals("ACCEPTED") ? other : order();
        assertThat(send(loser).at("/data/error/code").asText()).isEqualTo("CAPTURE_ALREADY_USED");
        assertThat(count("booking")).isOne();
        assertThat(heldPerNight()).containsExactly(1, 1);
        assertThat(reservedPerNight()).containsExactly(1, 1);
    }

    @Test
    void anAcceptedOrderWritesTheBookingThePaymentAndTheHistory() {
        var order = order().put("paymentProvider", "VNPAY").put("fxQuoteId", "fx-1").put("fxRate", 25000.5);
        order.putObject("gatewayAmount").put("amount", 3000060).put("currency", "VND");
        send(order);

        assertThat(shard.queryForMap("SELECT * FROM booking"))
                .containsEntry("order_id", "o-1").containsEntry("quote_id", quote).containsEntry("status", "PENDING")
                .containsEntry("version", 1).containsEntry("room_name", "Double")
                .containsEntry("customer_name", "Example Customer").containsEntry("customer_email", "customer@example.com")
                .containsEntry("total_amount", 12000L).containsEntry("currency", "USD")
                .containsEntry("property_timezone", "Asia/Ho_Chi_Minh").containsEntry("review_eligible_from", null);
        assertThat(shard.queryForMap("SELECT *, paid_at = '2026-12-01T15:03:00Z' AS paid_at_matches FROM payment"))
                .containsEntry("cp_payment_id", "pay-1").containsEntry("status", "SUCCEEDED")
                .containsEntry("capture_reference", "PAYPAL-CAPTURE-ID-1")
                .containsEntry("base_amount", 12000L).containsEntry("base_currency", "USD")
                .containsEntry("gateway_amount", 3000060L).containsEntry("gateway_currency", "VND")
                .containsEntry("fx_rate", new BigDecimal("25000.5000000000")).containsEntry("paid_at_matches", true);
        assertThat(shard.queryForMap("SELECT * FROM booking_status_history"))
                .containsEntry("version", 1).containsEntry("change_kind", "STATUS").containsEntry("from_status", null)
                .containsEntry("to_status", "PENDING").containsEntry("actor", "CUSTOMER");
        assertThat(shard.queryForMap("SELECT hold_status, used_by_order_id FROM booking_quote"))
                .containsEntry("hold_status", "CONVERTED").containsEntry("used_by_order_id", "o-1");
    }

    @Test
    void theNightsMoveFromHeldToReservedAndOtherHoldsStay() {
        addQuote(UUID.randomUUID(), "qr-002", "c-10");
        send(order());
        assertThat(heldPerNight()).containsExactly(1, 1);
        assertThat(reservedPerNight()).containsExactly(1, 1);
    }

    @Test
    void anOrderForTwoRoomsWithAPackageReservesBothAndKeepsThePackage() {
        shard.update("UPDATE booking_quote SET quantity = 2, discount_package_id = ?", DISCOUNT_PACKAGE);
        shard.update("UPDATE quote_hold_night SET quantity = 2");
        shard.update("UPDATE room_inventory_day SET held_quantity = 2");
        assertThat(send(order().put("quantity", 2)).at("/data/orderDecision").asText()).isEqualTo("ACCEPTED");
        assertThat(heldPerNight()).containsExactly(0, 0);
        assertThat(reservedPerNight()).containsExactly(2, 2);
        assertThat(shard.queryForMap("SELECT quantity, discount_package_id FROM booking"))
                .containsEntry("quantity", 2).containsEntry("discount_package_id", DISCOUNT_PACKAGE);
    }

    @Test
    void aPendingBookingSurvivesTheHoldDeadline() {
        var first = send(order());
        shard.update("UPDATE booking_quote SET expires_at = now() - interval '1 day'");
        new HoldExpiry(DATABASES_UNDER_TEST).sweep();
        assertThat(holdStatus()).isEqualTo("CONVERTED");
        assertThat(reservedPerNight()).containsExactly(1, 1);
        assertThat(shard.queryForObject("SELECT status FROM booking", String.class)).isEqualTo("PENDING");
        assertThat(send(order())).isEqualTo(first);
    }

    @Test
    void aPaidHoldIsHonouredWhenTheRoomIsNoLongerForSale() {
        shard.update("UPDATE room_snapshot SET status = 'ARCHIVED', bookable = false, quantity = 0, price_amount = 99999");
        assertThat(send(order()).at("/data/orderDecision").asText()).isEqualTo("ACCEPTED");
        assertThat(shard.queryForObject("SELECT total_amount FROM booking", Long.class)).isEqualTo(12000);
    }

    @Test
    void aHoldWithAMissingNightIsNotAccepted() {
        shard.update("DELETE FROM quote_hold_night WHERE stay_date = ?", ARRIVAL);
        assertThat(send(order()).at("/error/code").asText()).isEqualTo("TEMPORARILY_UNAVAILABLE");
        assertThat(count("booking")).isZero();
        assertThat(heldPerNight()).containsExactly(1, 1);
    }

    @Test
    void aBookingNeverExistsWithoutItsLocator() {
        var directory = DATABASES_UNDER_TEST.directory();
        directory.execute("ALTER TABLE booking_locator ADD CONSTRAINT no_booking CHECK (ref_type <> 'BOOKING')");
        try {
            assertThat(send(order()).at("/error/code").asText()).isEqualTo("TEMPORARILY_UNAVAILABLE");
        } finally {
            directory.execute("ALTER TABLE booking_locator DROP CONSTRAINT no_booking");
        }
        // CP may ask for the decision with PP-06b and never resend, so nothing may be committed here.
        assertThat(count("booking")).isZero();
        assertThat(decisions()).isZero();
        assertThat(heldPerNight()).containsExactly(1, 1);

        var reply = send(order());
        assertThat(new ShardRouter(DATABASES_UNDER_TEST)
                .shardForBooking(UUID.fromString(reply.at("/data/bookingId").asText()))).isEqualTo(SHARD_2);
    }

    private static List<JsonNode> together(Callable<JsonNode> one, Callable<JsonNode> two) throws Exception {
        var start = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return one.call();
            });
            var second = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return two.call();
            });
            return List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));
        }
    }

    /** The reply, the same reply again from another instance, one row, and no booking. */
    private void assertRejected(ObjectNode order, String code) {
        var reply = send(order);
        assertThat(reply.at("/data/orderDecision").asText()).isEqualTo("REJECTED");
        assertThat(reply.at("/data/error/code").asText()).isEqualTo(code);
        assertThat(send(service(this::accept), order)).isEqualTo(reply);
        assertThat(decisions()).isOne();
        assertThat(accepted.get()).isZero();
    }

    private static JsonNode rejection(String code) {
        var data = new ObjectMapper().createObjectNode().put("orderId", "o-1").put("orderDecision", "REJECTED")
                .putNull("bookingId");
        data.putObject("error").put("code", code).put("message", "The quote does not exist.").put("retryable", false);
        return new ObjectMapper().createObjectNode().set("data", data);
    }

    private int decisions() {
        return count("order_decision");
    }

    private int count(String table) {
        return shard.queryForObject("SELECT count(*) FROM " + table, Integer.class);
    }

    private String holdStatus() {
        return shard.queryForObject("SELECT hold_status FROM booking_quote WHERE quote_id = ?", String.class, quote);
    }

    private List<Integer> heldPerNight() {
        return shard.queryForList("SELECT held_quantity FROM room_inventory_day ORDER BY stay_date", Integer.class);
    }

    private List<Integer> reservedPerNight() {
        return shard.queryForList("SELECT reserved_quantity FROM room_inventory_day ORDER BY stay_date", Integer.class);
    }
}
