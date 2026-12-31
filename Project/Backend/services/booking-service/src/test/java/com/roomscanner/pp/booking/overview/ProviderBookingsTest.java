package com.roomscanner.pp.booking.overview;

import static com.roomscanner.pp.booking.overview.OverviewFixture.book;
import static com.roomscanner.pp.booking.overview.OverviewFixture.operation;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.StreamSupport;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.roomscanner.pp.booking.BookingDatabasesTestSupport;
import com.roomscanner.pp.booking.shard.ShardRouter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** The Bookings pages' API (M2-62) on real databases: the list, one booking, Archive and Unarchive. */
class ProviderBookingsTest extends BookingDatabasesTestSupport {

    private record Answer(int status, JsonNode body) {
        String error() {
            return body.at("/error/code").asText();
        }
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    private final JdbcTemplate shard1 = DATABASES_UNDER_TEST.shard(SHARD_1);
    private final JdbcTemplate shard2 = DATABASES_UNDER_TEST.shard(SHARD_2);
    private final MockMvc http = MockMvcBuilders.standaloneSetup(new ProviderBookingController(
                    new ProviderBookingQuery(DATABASES_UNDER_TEST, new ShardRouter(DATABASES_UNDER_TEST)),
                    new RoomNightsQuery(DATABASES_UNDER_TEST, new ShardRouter(DATABASES_UNDER_TEST)),
                    new BookingArchive(DATABASES_UNDER_TEST, new ShardRouter(DATABASES_UNDER_TEST))))
            .setControllerAdvice(new OverviewExceptionHandler()).build();
    private final UUID provider = UUID.randomUUID();

    @BeforeEach
    void empty() {
        emptyAllTables();
    }

    // The list

    /** The provider's branches are on both shards. New requests come first, the rest by arrival, the newest first. */
    @Test
    void theListHasTheProvidersBookingsFromEveryShardWithNewRequestsFirst() throws Exception {
        UUID approved = book(DATABASES_UNDER_TEST, SHARD_1, provider, "APPROVED", 1);
        UUID oldRequest = book(DATABASES_UNDER_TEST, SHARD_2, provider, "PENDING", 5);
        UUID completed = book(DATABASES_UNDER_TEST, SHARD_2, provider, "COMPLETED", 3);
        UUID newRequest = book(DATABASES_UNDER_TEST, SHARD_1, provider, "PENDING", 2);
        book(DATABASES_UNDER_TEST, SHARD_1, UUID.randomUUID(), "PENDING", 0); // another provider's

        Answer answer = send(get("/api/v1/bookings").header("X-Provider-Id", provider));

        assertThat(answer.status()).isEqualTo(200);
        assertThat(ids(answer.body())).containsExactly(newRequest.toString(), oldRequest.toString(),
                approved.toString(), completed.toString());
    }

    @Test
    void aListRowHasTheFieldsOfTheWebApp() throws Exception {
        UUID booking = book(DATABASES_UNDER_TEST, SHARD_2, provider, "APPROVED", 1);
        Map<String, Object> stored = shard2.queryForMap("SELECT branch_id, room_id FROM booking");

        JsonNode row = send(get("/api/v1/bookings").header("X-Provider-Id", provider)).body().get(0);

        assertThat(row).isEqualTo(JSON.readTree("""
                {"bookingId": "%s", "orderId": "o-%1$s", "providerId": "%s", "providerName": null, "branchId": "%s",
                 "branchAddress": null, "roomId": "%s", "roomName": "Double", "checkIn": "2027-01-10",
                 "checkOut": "2027-01-12", "quantity": 1, "adults": 2, "children": 0, "reservationVersion": 1,
                 "bookingStatus": "APPROVED", "totalAmount": {"amount": 12000, "currency": "USD"},
                 "propertyTimeZone": "Asia/Ho_Chi_Minh", "customerName": null, "receivedAt": "%s", "archivedAt": null}
                """.formatted(booking, provider, stored.get("branch_id"), stored.get("room_id"),
                moment(shard2, "SELECT paid_at FROM payment"))));
    }

    @Test
    void theGuestsNameAndTheArchiveTimeAreShownWhenThereAreSome() throws Exception {
        book(DATABASES_UNDER_TEST, SHARD_1, provider, "COMPLETED", 1);
        shard1.update("UPDATE booking SET customer_name = 'Linh Tran', provider_archived_at = now() - interval '1 hour'");

        JsonNode row = send(get("/api/v1/bookings").header("X-Provider-Id", provider)).body().get(0);

        assertThat(row.path("customerName").asText()).isEqualTo("Linh Tran");
        assertThat(row.path("archivedAt").asText()).isEqualTo(moment(shard1, "SELECT provider_archived_at FROM booking"));
    }

    @Test
    void aProviderWithoutBookingsGetsAnEmptyList() throws Exception {
        book(DATABASES_UNDER_TEST, SHARD_1, UUID.randomUUID(), "PENDING", 1);

        Answer answer = send(get("/api/v1/bookings").header("X-Provider-Id", provider));

        assertThat(answer.status()).isEqualTo(200);
        assertThat(answer.body()).isEqualTo(JSON.readTree("[]"));
    }

    /** One shard that does not answer is enough for 503: a list without its bookings would look complete. */
    @Test
    void aShardThatDoesNotAnswerGives503NotAShorterList() throws Exception {
        book(DATABASES_UNDER_TEST, SHARD_1, provider, "PENDING", 1);
        book(DATABASES_UNDER_TEST, SHARD_2, provider, "PENDING", 1);
        shard2.execute("ALTER TABLE booking RENAME TO booking_away");
        try {
            Answer answer = send(get("/api/v1/bookings").header("X-Provider-Id", provider));

            assertThat(answer.status()).isEqualTo(503);
            assertThat(answer.error()).isEqualTo("TEMPORARILY_UNAVAILABLE");
            assertThat(answer.body().at("/error/retryable").asBoolean()).isTrue();
        } finally {
            shard2.execute("ALTER TABLE booking_away RENAME TO booking");
        }
    }

    // One booking

    @Test
    void theDetailHasThePriceTheDatesAndTheNewestMoneyReturn() throws Exception {
        UUID booking = book(DATABASES_UNDER_TEST, SHARD_2, provider, "CANCELLED_BY_PROVIDER", 3);
        shard2.update("UPDATE booking_quote SET subtotal_amount = 13334, discount_percent = 10");
        shard2.update("""
                UPDATE booking SET customer_name = 'Linh Tran', version = 3, approved_at = now() - interval '2 days',
                    review_eligible_from = '2027-01-09T17:00:00Z', cancelled_at = now() - interval '1 day',
                    cancellation_reason = 'A pipe burst.'
                """);
        operation(shard2, booking, "RELEASE", "SUCCEEDED", "PROVIDER_APPROVED", "rel-1", null, 120);
        operation(shard2, booking, "RETURN_PAYOUT", "FAILED", "PROVIDER_CANCELLED", null, "RECEIVER_UNREGISTERED", 60);
        operation(shard2, booking, "RETURN_PAYOUT", "PENDING", "PROVIDER_CANCELLED", "po-2", null, 5);

        Answer answer = send(get("/api/v1/bookings/{id}", booking).header("X-Provider-Id", provider));

        assertThat(answer.status()).isEqualTo(200);
        JsonNode detail = answer.body();
        assertThat(detail.path("bookingStatus").asText()).isEqualTo("CANCELLED_BY_PROVIDER");
        assertThat(detail.path("reservationVersion").asInt()).isEqualTo(3);
        assertThat(detail.path("customerName").asText()).isEqualTo("Linh Tran");
        assertThat(detail.path("membership").asText()).isEqualTo("PREMIUM");
        assertThat(detail.path("subtotalAmount")).isEqualTo(JSON.readTree("{\"amount\": 13334, \"currency\": \"USD\"}"));
        assertThat(detail.path("totalAmount")).isEqualTo(JSON.readTree("{\"amount\": 12000, \"currency\": \"USD\"}"));
        assertThat(detail.path("discountPercent").decimalValue()).isEqualByComparingTo("10");
        assertThat(detail.path("approvedAt").asText()).isEqualTo(moment(shard2, "SELECT approved_at FROM booking"));
        assertThat(detail.path("reviewEligibleFrom").asText()).isEqualTo("2027-01-09T17:00:00Z");
        assertThat(detail.path("cancelledAt").asText()).isEqualTo(moment(shard2, "SELECT cancelled_at FROM booking"));
        assertThat(detail.path("cancellationReason").asText()).isEqualTo("A pipe burst.");
        assertThat(detail.path("receivedAt").asText()).isEqualTo(moment(shard2, "SELECT paid_at FROM payment"));
        assertThat(detail.path("moneyReturn")).isEqualTo(JSON.readTree("""
                {"status": "PENDING", "reference": "po-2", "failureCode": null, "updatedAt": "%s"}
                """.formatted(moment(shard2, "SELECT updated_at FROM payment_operation WHERE gateway_reference = 'po-2'"))));
    }

    /** Approving asks for a release: that is the provider being paid, not money going back. */
    @Test
    void aBookingWithoutACancellationHasNoMoneyReturnAndNoDiscount() throws Exception {
        UUID booking = book(DATABASES_UNDER_TEST, SHARD_1, provider, "APPROVED", 1);
        operation(shard1, booking, "RELEASE", "SUCCEEDED", "PROVIDER_APPROVED", "rel-1", null, 10);

        JsonNode detail = send(get("/api/v1/bookings/{id}", booking).header("X-Provider-Id", provider)).body();

        assertThat(detail.path("moneyReturn").isNull()).isTrue();
        assertThat(detail.path("discountPercent").isNull()).isTrue();
        assertThat(detail.path("cancelledAt").isNull()).isTrue();
        assertThat(detail.path("subtotalAmount")).isEqualTo(JSON.readTree("{\"amount\": 12000, \"currency\": \"USD\"}"));
    }

    /** The same answer for another provider's booking and one that does not exist. */
    @Test
    void anotherProvidersBookingIsNotFound() throws Exception {
        UUID theirs = book(DATABASES_UNDER_TEST, SHARD_1, UUID.randomUUID(), "APPROVED", 1);

        for (UUID booking : List.of(theirs, UUID.randomUUID())) {
            Answer answer = send(get("/api/v1/bookings/{id}", booking).header("X-Provider-Id", provider));

            assertThat(answer.status()).isEqualTo(404);
            assertThat(answer.error()).isEqualTo("BOOKING_NOT_FOUND");
        }
    }

    @Test
    void aBookingOnAShardThatIsNotConfiguredGives503() throws Exception {
        UUID booking = UUID.randomUUID();
        UUID branch = UUID.randomUUID();
        JdbcTemplate directory = DATABASES_UNDER_TEST.directory();
        directory.update("INSERT INTO branch_shard_map (branch_id, shard_id) VALUES (?, 9)", branch);
        directory.update("INSERT INTO booking_locator (ref_type, ref_value, branch_id, shard_id) VALUES ('BOOKING', ?, ?, 9)",
                booking, branch);

        Answer answer = send(get("/api/v1/bookings/{id}", booking).header("X-Provider-Id", provider));

        assertThat(answer.status()).isEqualTo(503);
        assertThat(answer.error()).isEqualTo("TEMPORARILY_UNAVAILABLE");
    }

    @Test
    void aRequestWithoutTheProviderOrWithAWrongIdIsRefused() throws Exception {
        assertThat(send(get("/api/v1/bookings")).status()).isEqualTo(401);
        assertThat(send(get("/api/v1/bookings/{id}", UUID.randomUUID())).error()).isEqualTo("UNAUTHORIZED");
        Answer wrongId = send(get("/api/v1/bookings/not-a-uuid").header("X-Provider-Id", provider));
        assertThat(wrongId.status()).isEqualTo(400);
        assertThat(wrongId.error()).isEqualTo("VALIDATION_ERROR");
    }

    // Archive and Unarchive

    @ParameterizedTest
    @ValueSource(strings = {"CANCELLED_BY_CUSTOMER", "CANCELLED_BY_PROVIDER", "COMPLETED"})
    void aBookingThatIsOverIsArchivedWithoutChangingItsStatusOrVersion(String status) throws Exception {
        UUID booking = book(DATABASES_UNDER_TEST, SHARD_2, provider, status, 1);
        shard2.update("UPDATE booking SET version = 2");

        Answer answer = send(post("/api/v1/bookings/{id}/archive", booking).header("X-Provider-Id", provider));

        assertThat(answer.status()).isEqualTo(200);
        assertThat(answer.body()).isEqualTo(JSON.readTree("""
                {"bookingId": "%s", "bookingStatus": "%s", "reservationVersion": 2, "archivedAt": "%s"}
                """.formatted(booking, status, moment(shard2, "SELECT provider_archived_at FROM booking"))));
        assertThat(shard2.queryForMap("SELECT status, version FROM booking"))
                .isEqualTo(Map.of("status", status, "version", 2));
        assertThat(count(shard2, "booking_status_history")).isOne();
        assertThat(count(shard2, "outbox_event")).isZero(); // CP is not told
    }

    /** The running service completes the stay by itself (M2-76). Before that, Archive is refused. */
    @Test
    void aStayThatIsOverIsCompletedByTheServiceAndCanThenBeArchived() throws Exception {
        UUID booking = book(DATABASES_UNDER_TEST, SHARD_2, provider, "APPROVED", 9);
        shard2.update("UPDATE booking SET check_in = current_date - 5, check_out = current_date - 3");
        RequestBuilder archive = post("/api/v1/bookings/{id}/archive", booking).header("X-Provider-Id", provider);
        assertThat(send(archive).error()).isEqualTo("BOOKING_NOT_ARCHIVABLE");

        try (var service = startService("localhost:1", "--spring.kafka.listener.auto-startup=false",
                "--booking.completion.check=PT0.2S")) {
            await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(
                    send(get("/api/v1/bookings").header("X-Provider-Id", provider)).body().get(0).path("bookingStatus")
                            .asText()).isEqualTo("COMPLETED"));
        }

        Answer answer = send(archive);
        assertThat(answer.status()).isEqualTo(200);
        assertThat(answer.body().path("bookingStatus").asText()).isEqualTo("COMPLETED");
        assertThat(answer.body().path("archivedAt").isNull()).isFalse();
    }

    /** A second click keeps the first time. */
    @Test
    void archivingAgainKeepsTheFirstTime() throws Exception {
        UUID booking = book(DATABASES_UNDER_TEST, SHARD_1, provider, "COMPLETED", 1);
        shard1.update("UPDATE booking SET provider_archived_at = '2026-12-20T03:00:00Z'");

        Answer answer = send(post("/api/v1/bookings/{id}/archive", booking).header("X-Provider-Id", provider));

        assertThat(answer.status()).isEqualTo(200);
        assertThat(answer.body().path("archivedAt").asText()).isEqualTo("2026-12-20T03:00:00Z");
    }

    /** A new or confirmed booking is still open: archiving it would hide a stay that may still happen. */
    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "APPROVED"})
    void aBookingThatIsNotOverCannotBeArchived(String status) throws Exception {
        UUID booking = book(DATABASES_UNDER_TEST, SHARD_1, provider, status, 1);

        Answer answer = send(post("/api/v1/bookings/{id}/archive", booking).header("X-Provider-Id", provider));

        assertThat(answer.status()).isEqualTo(409);
        assertThat(answer.error()).isEqualTo("BOOKING_NOT_ARCHIVABLE");
        assertThat(shard1.queryForObject("SELECT provider_archived_at FROM booking", OffsetDateTime.class)).isNull();
    }

    /** Checked before the status, so a 409 says nothing about someone else's booking. */
    @Test
    void anotherProvidersBookingCannotBeArchivedOrUnarchived() throws Exception {
        UUID theirs = book(DATABASES_UNDER_TEST, SHARD_1, UUID.randomUUID(), "PENDING", 1);

        for (String action : List.of("archive", "unarchive")) {
            Answer answer = send(post("/api/v1/bookings/{id}/" + action, theirs).header("X-Provider-Id", provider));

            assertThat(answer.status()).isEqualTo(404);
            assertThat(answer.error()).isEqualTo("BOOKING_NOT_FOUND");
        }
        assertThat(count(shard1, "booking WHERE provider_archived_at IS NOT NULL")).isZero();
    }

    /** The answer has {@code archivedAt: null}: the web app tells an archive answer from an approve answer by it. */
    @Test
    void unarchivingBringsTheBookingBackWithArchivedAtNull() throws Exception {
        UUID booking = book(DATABASES_UNDER_TEST, SHARD_2, provider, "CANCELLED_BY_CUSTOMER", 1);
        shard2.update("UPDATE booking SET provider_archived_at = now()");

        Answer answer = send(post("/api/v1/bookings/{id}/unarchive", booking).header("X-Provider-Id", provider));

        assertThat(answer.status()).isEqualTo(200);
        assertThat(answer.body()).isEqualTo(JSON.readTree("""
                {"bookingId": "%s", "bookingStatus": "CANCELLED_BY_CUSTOMER", "reservationVersion": 1, "archivedAt": null}
                """.formatted(booking)));
        assertThat(shard2.queryForObject("SELECT provider_archived_at FROM booking", OffsetDateTime.class)).isNull();
        assertThat(send(get("/api/v1/bookings").header("X-Provider-Id", provider)).body().get(0).path("archivedAt")
                .isNull()).isTrue();
    }

    @Test
    void unarchivingABookingThatIsNotArchivedChangesNothing() throws Exception {
        UUID booking = book(DATABASES_UNDER_TEST, SHARD_1, provider, "APPROVED", 1);

        Answer answer = send(post("/api/v1/bookings/{id}/unarchive", booking).header("X-Provider-Id", provider));

        assertThat(answer.status()).isEqualTo(200);
        assertThat(answer.body().path("archivedAt").isNull()).isTrue();
        assertThat(answer.body().path("bookingStatus").asText()).isEqualTo("APPROVED");
    }

    private Answer send(RequestBuilder request) throws Exception {
        var response = http.perform(request).andReturn().getResponse();
        return new Answer(response.getStatus(), JSON.readTree(response.getContentAsString()));
    }

    private static List<String> ids(JsonNode list) {
        return StreamSupport.stream(list.spliterator(), false).map(row -> row.path("bookingId").asText()).toList();
    }

    private static String moment(JdbcTemplate shard, String sql) {
        return shard.queryForObject(sql, OffsetDateTime.class).toInstant().toString();
    }

    private static int count(JdbcTemplate shard, String tableAndCondition) {
        return shard.queryForObject("SELECT count(*) FROM " + tableAndCondition, Integer.class);
    }
}
