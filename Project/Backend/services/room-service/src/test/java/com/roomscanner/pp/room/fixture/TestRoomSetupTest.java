package com.roomscanner.pp.room.fixture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.roomscanner.pp.room.RoomServiceTestSupport;
import com.roomscanner.pp.room.fixture.TestRoomSetup.Result;
import com.roomscanner.pp.room.fixture.TestRoomSetup.SetupException;
import com.roomscanner.pp.room.fixture.TestRoomSetup.Stay;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatus;

/** M2-49a (#156): the test room setup, run over HTTP against the real Room Service. */
class TestRoomSetupTest extends RoomServiceTestSupport {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 21);
    private static final LocalDate ARRIVAL = LocalDate.of(2027, 2, 1);

    @LocalServerPort
    private int port;

    @TempDir
    private Path temp;

    private final ByteArrayOutputStream log = new ByteArrayOutputStream();

    @Test
    void firstRunCreatesOneBranchAndASingleAndAMultiUnitRoom() throws Exception {
        Result result = setUp(alice);

        assertThat(result.branch().created()).isTrue();
        assertThat(result.rooms().values()).allMatch(room -> room.fixture().created());
        assertThat(count("US", "branch")).isEqualTo(1);
        assertThat(count("US", "room")).isEqualTo(2);
        assertThat(count("VN", "room")).isZero();

        JsonNode single = get(alice, "/api/v1/rooms/" + roomId(result, "single")).getBody();
        JsonNode multi = get(alice, "/api/v1/rooms/" + roomId(result, "multi")).getBody();
        assertThat(single.get("quantity").asInt()).isEqualTo(1);
        assertThat(multi.get("quantity").asInt()).isGreaterThanOrEqualTo(2);
        for (JsonNode room : List.of(single, multi)) {
            assertThat(room.get("branchId").asText()).isEqualTo(result.branch().id().toString());
            assertThat(room.get("bookable").asBoolean()).isTrue();
            // CP charges only USD (CP contract: M2 quotes are USD, no conversion).
            assertThat(room.at("/pricePerNight/currency").asText()).isEqualTo("USD");
            assertThat(room.at("/pricePerNight/amount").asLong()).isEqualTo(5_000);
            assertThat(room.get("availableFrom").isNull()).isTrue();
            assertThat(room.get("availableUntil").isNull()).isTrue();
            assertThat(room.get("description").asText()).startsWith("Test-only fixture (M2-49a)");
        }
    }

    @Test
    void aRepeatRunReusesTheIdsWithoutAddingRoomsOrInventory() throws Exception {
        Result first = setUp(alice);
        int events = count("US", "outbox_event");

        Result second = setUp(alice);

        assertThat(second.branch().id()).isEqualTo(first.branch().id());
        assertThat(second.rooms()).allSatisfy((key, room) ->
                assertThat(room.fixture().id()).isEqualTo(first.rooms().get(key).fixture().id()));
        assertThat(second.branch().created()).isFalse();
        assertThat(second.rooms().values()).noneMatch(room -> room.fixture().created());
        assertThat(count("US", "branch")).isEqualTo(1);
        assertThat(count("US", "room")).isEqualTo(2);
        assertThat(shard("US").queryForObject("SELECT sum(quantity) FROM room", Integer.class)).isEqualTo(4);
        // No new room.upserted, so Booking's room_snapshot and inventory stay as they were.
        assertThat(count("US", "outbox_event")).isEqualTo(events);
        assertThat(second.stays()).isEqualTo(first.stays());
    }

    @Test
    void eachCaseGetsItsOwnNightsWithTheRoomsWholeQuantityFree() throws Exception {
        Result result = setUp(alice);

        assertThat(result.stays()).extracting(Stay::testCase, Stay::roomKey, Stay::checkIn, Stay::checkOut, Stay::available)
                .containsExactly(
                        tuple("1. Happy path", "multi", ARRIVAL, ARRIVAL.plusDays(2), 3),
                        tuple("2. Declined, then retry", "multi", ARRIVAL.plusDays(3),
                                ARRIVAL.plusDays(5), 3),
                        tuple("3. Last-room race", "single", ARRIVAL, ARRIVAL.plusDays(2), 1),
                        tuple("4. Lost PP-04 reply", "multi", ARRIVAL.plusDays(6),
                                ARRIVAL.plusDays(8), 3));
        // Nights of the same room never overlap, so one case's bookings don't change another case's availability.
        List<Stay> multi = result.stays().stream().filter(stay -> stay.roomKey().equals("multi")).toList();
        for (int i = 1; i < multi.size(); i++) {
            assertThat(multi.get(i).checkIn()).isAfterOrEqualTo(multi.get(i - 1).checkOut());
        }
        assertThat(TestRoomSetup.defaultArrival(TODAY)).isEqualTo(LocalDate.of(2027, 1, 25));
    }

    @Test
    void writesTheIdsAndDatesToTheOutputFile() throws Exception {
        Path out = temp.resolve("test-rooms.json");
        Result result = TestRoomSetup.run(options(alice, "--out", out.toString()), new PrintStream(log));

        JsonNode file = new ObjectMapper().readTree(Files.readString(out));
        assertThat(file.at("/branch/branchId").asText()).isEqualTo(result.branch().id().toString());
        assertThat(file.at("/rooms/single/roomId").asText()).isEqualTo(roomId(result, "single"));
        assertThat(file.at("/rooms/multi/quantity").asInt()).isEqualTo(3);
        assertThat(file.at("/stays/2/case").asText()).isEqualTo("3. Last-room race");
        assertThat(file.at("/stays/2/checkIn").asText()).isEqualTo("2027-02-01");
        assertThat(Files.readString(out)).doesNotContain(alice.toString());
    }

    @Test
    void anotherProviderGetsItsOwnFixtures() throws Exception {
        Result alices = setUp(alice);
        Result bobs = setUp(bob);

        assertThat(bobs.branch().id()).isNotEqualTo(alices.branch().id());
        assertThat(count("US", "room")).isEqualTo(4);
    }

    @Test
    void refusesToWriteToAHostNotNamedAsDisposable() {
        assertThatThrownBy(() -> TestRoomSetup.run(TestRoomSetup.parse(
                new String[] {"--base-url", "http://machine4:8080", "--provider", alice.toString()},
                Map.of(), TODAY), new PrintStream(log)))
                .isInstanceOf(SetupException.class)
                .hasMessageContaining("Refusing to write to machine4")
                .satisfies(e -> assertThat(((SetupException) e).exitCode).isEqualTo(2));
    }

    @Test
    void writesOnlyToLoopbackOrANamedHost() throws Exception {
        TestRoomSetup.checkDisposable(URI.create("http://localhost:8080/"), Set.of());
        TestRoomSetup.checkDisposable(URI.create("http://127.0.0.1:8080/"), Set.of());
        TestRoomSetup.checkDisposable(URI.create("http://127.10.20.255:8080/"), Set.of());
        TestRoomSetup.checkDisposable(URI.create("http://test-box:8080/"), Set.of("test-box"));
        for (String notLocal : List.of("http://localhost.example.com/", "http://127.rooms.invalid:8080/",
                "http://127.0.0.1.example.com/", "http://127.0.0.256/")) {
            assertThatThrownBy(() -> TestRoomSetup.checkDisposable(URI.create(notLocal), Set.of()))
                    .as(notLocal).isInstanceOf(SetupException.class).hasMessageContaining("Refusing to write");
        }
    }

    @Test
    void aDryRunReadsWithoutWriting() throws Exception {
        Result result = TestRoomSetup.run(options(alice, "--dry-run"), new PrintStream(log));

        assertThat(result.branch().id()).isNull();
        assertThat(count("US", "branch")).isZero();
        assertThat(count("US", "room")).isZero();
        assertThat(log.toString()).contains("MISSING  PP test fixtures (M2-49a)");
    }

    @Test
    void aReplyThatIsNotAListFailsInsteadOfLookingLikeNoFixtures() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            byte[] page = "<html><body>Welcome</body></html>".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/html");
            exchange.sendResponseHeaders(200, page.length);
            exchange.getResponseBody().write(page);
            exchange.close();
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort();
            assertThatThrownBy(() -> TestRoomSetup.run(TestRoomSetup.parse(new String[] {"--base-url", url,
                    "--provider", alice.toString(), "--arrival", ARRIVAL.toString(), "--dry-run"}, Map.of(), TODAY),
                    new PrintStream(log)))
                    .isInstanceOf(SetupException.class)
                    .hasMessageContaining("did not answer a JSON list")
                    .satisfies(e -> assertThat(((SetupException) e).exitCode).isEqualTo(1));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void aRoomThatNoLongerMatchesIsReportedInsteadOfDuplicated() throws Exception {
        Result first = setUp(alice);
        // The Rooms API cannot edit a room, so change it in the shard as a manual change would.
        shard("US").update("UPDATE room SET quantity = 5 WHERE room_id = ?", first.rooms().get("multi").fixture().id());

        assertThatThrownBy(() -> setUp(alice))
                .isInstanceOf(SetupException.class)
                .hasMessageContaining("quantity 5, expected 3")
                .hasMessageContaining("another test provider account")
                .satisfies(e -> assertThat(((SetupException) e).exitCode).isEqualTo(3));
        assertThat(count("US", "room")).isEqualTo(2);
    }

    @Test
    void aRoomInAnotherCurrencyIsReported() throws Exception {
        Result first = setUp(alice);
        shard("US").update("UPDATE room SET currency = 'VND' WHERE room_id = ?", first.rooms().get("single").fixture().id());

        assertThatThrownBy(() -> setUp(alice))
                .isInstanceOf(SetupException.class)
                .hasMessageContaining("currency VND, expected USD")
                .satisfies(e -> assertThat(((SetupException) e).exitCode).isEqualTo(3));
    }

    @Test
    void aRunCutShortAfterTheBranchFinishesWithoutASecondBranch() throws Exception {
        var branch = post(alice, "/api/v1/branches", Map.of("name", "PP test fixtures (M2-49a)",
                "addressLine", "1 Test Street", "cityCode", "new-york", "postcode", "10001"));
        assertThat(branch.getStatusCode()).isEqualTo(HttpStatus.CREATED);

        Result result = setUp(alice);

        assertThat(result.branch().id().toString()).isEqualTo(branch.getBody().get("branchId").asText());
        assertThat(result.branch().created()).isFalse();
        assertThat(count("US", "branch")).isEqualTo(1);
        assertThat(count("US", "room")).isEqualTo(2);
    }

    @Test
    void rejectsMissingIdentityAndPastArrival() {
        String url = "http://localhost:" + port;
        assertThatThrownBy(() -> TestRoomSetup.parse(new String[] {"--base-url", url}, Map.of(), TODAY))
                .hasMessageContaining(TestRoomSetup.TOKEN_ENV);
        assertThatThrownBy(() -> TestRoomSetup.parse(new String[] {"--base-url", url, "--arrival", "2026-12-20"},
                Map.of(TestRoomSetup.TOKEN_ENV, "token"), TODAY))
                .hasMessageContaining("in the past");
    }

    @ParameterizedTest
    @ValueSource(strings = {"secret\npart", "secret\r\npart", "secret part", "secret\u0000part", "secret\u2028part"})
    void aTokenThatCannotBeAHeaderIsRefusedWithoutShowingIt(String token) {
        assertThatThrownBy(() -> TestRoomSetup.run(TestRoomSetup.parse(
                new String[] {"--base-url", "http://localhost:" + port, "--dry-run"},
                Map.of(TestRoomSetup.TOKEN_ENV, token), TODAY), new PrintStream(log)))
                .isInstanceOf(SetupException.class)
                .hasMessageContaining(TestRoomSetup.TOKEN_ENV)
                .hasMessageNotContainingAny("secret", "part")
                .hasNoCause()
                .satisfies(e -> assertThat(((SetupException) e).exitCode).isEqualTo(2));
        assertThat(log.toString()).doesNotContain("secret");
    }

    @Test
    void aLineBreakAfterTheTokenIsLeftOut() throws Exception {
        assertThat(TestRoomSetup.parse(new String[] {"--base-url", "http://localhost:" + port},
                Map.of(TestRoomSetup.TOKEN_ENV, "a.b-c_d\n"), TODAY).token()).isEqualTo("a.b-c_d");
    }

    private Result setUp(UUID provider) throws SetupException {
        return TestRoomSetup.run(options(provider), new PrintStream(log));
    }

    private TestRoomSetup.Options options(UUID provider, String... extra) throws SetupException {
        List<String> args = new ArrayList<>(List.of("--base-url", "http://localhost:" + port,
                "--provider", provider.toString(), "--arrival", ARRIVAL.toString()));
        args.addAll(List.of(extra));
        return TestRoomSetup.parse(args.toArray(String[]::new), Map.of(), TODAY);
    }

    private static String roomId(Result result, String key) {
        return result.rooms().get(key).fixture().id().toString();
    }
}
