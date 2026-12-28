package com.roomscanner.pp.room.fixture;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.PrintStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * M2-49a (#156). Sets up the test rooms of the joint checkout (M2-48b, CP #62) through the existing Rooms API: one
 * branch, a 1-unit room for the last-room race and a 3-unit room for direct checkout. A repeat run finds them by name
 * and reuses their IDs, so it never adds a branch, a room or inventory. Writes go only to a loopback host, or to a
 * host the operator names with {@code --allow-host} as a disposable test environment.
 *
 * <p>Only the JDK and Jackson, so it runs as a single-file program ({@code Project/Infra/scripts/setup-test-rooms.sh})
 * and {@code TestRoomSetupTest} drives it against the real service.
 */
public final class TestRoomSetup {

    static final String TOKEN_ENV = "PP_ACCESS_TOKEN";
    static final ZoneId VIETNAM = ZoneId.of("Asia/Ho_Chi_Minh");
    static final String MARKER = "Test-only fixture (M2-49a). Not a real room: book it only in joint checkout tests.";

    /** A US city, because CP charges only USD and does no conversion (CP contract: M2 quotes are USD). */
    static final BranchSpec BRANCH = new BranchSpec("PP test fixtures (M2-49a)", "1 Test Street", "new-york", "10001");
    static final String CURRENCY = "USD";
    /** In cents: 5000 is USD 50.00, the price of the 26 Dec run. */
    static final RoomSpec SINGLE = new RoomSpec("single", "M2-49a single unit (last-room race)", 1, 5_000L);
    static final RoomSpec MULTI = new RoomSpec("multi", "M2-49a multi unit (direct checkout)", 3, 5_000L);

    /** What to do when the fixtures differ: the Rooms API can neither edit nor archive a room or a branch yet. */
    static final String WAY_OUT = "The Rooms API cannot edit or archive a room or a branch yet: run with another test"
            + " provider account, which gets its own fixtures, or agree the change";

    private static final Pattern LOOPBACK_IPV4 = Pattern.compile("127(\\.(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)){3}");

    /** Each case of CP #62 gets its own nights, so it starts with the room's whole quantity free. */
    static final List<StaySpec> STAYS = List.of(
            new StaySpec("1. Happy path", MULTI, 0),
            new StaySpec("2. Declined, then retry", MULTI, 3),
            new StaySpec("3. Last-room race", SINGLE, 0),
            new StaySpec("4. Lost PP-04 reply", MULTI, 6));
    static final int NIGHTS = 2;

    record BranchSpec(String name, String addressLine, String cityCode, String postcode) {}

    record RoomSpec(String key, String name, int quantity, long pricePerNightMinor) {
        static final String ROOM_TYPE = "DOUBLE_BED";
        static final int MAX_GUESTS = 2;
    }

    record StaySpec(String testCase, RoomSpec room, int offsetDays) {}

    record Options(URI baseUrl, String token, UUID provider, Set<String> allowedHosts, LocalDate arrival,
                   Path out, boolean dryRun) {}

    /** {@code created} is false when the fixture was found and reused. A dry run leaves the ID of a missing one null. */
    record Fixture(String name, UUID id, boolean created) {}

    record RoomFixture(Fixture fixture, int quantity) {}

    record Stay(String testCase, String roomKey, UUID roomId, LocalDate checkIn, LocalDate checkOut, int available) {}

    record Result(String host, boolean dryRun, Fixture branch, Map<String, RoomFixture> rooms, List<Stay> stays) {}

    /** Exit code 2: usage or refused host. 3: fixtures differ from the spec or are duplicated. 1: an API call failed. */
    static final class SetupException extends Exception {
        final int exitCode;

        SetupException(int exitCode, String message) {
            super(message);
            this.exitCode = exitCode;
        }
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    private final Options options;
    private final PrintStream log;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    private TestRoomSetup(Options options, PrintStream log) {
        this.options = options;
        this.log = log;
    }

    public static void main(String[] args) {
        try {
            Result result = run(parse(args, System.getenv(), LocalDate.now(VIETNAM)), System.out);
            System.out.print(summary(result));
        } catch (SetupException e) {
            System.err.println("FAILED   " + e.getMessage());
            System.exit(e.exitCode);
        }
    }

    static Result run(Options options, PrintStream log) throws SetupException {
        if (!options.dryRun()) {
            checkDisposable(options.baseUrl(), options.allowedHosts());
        }
        Result result = new TestRoomSetup(options, log).setUp();
        if (options.out() != null) {
            write(options.out(), result);
        }
        return result;
    }

    static Options parse(String[] args, Map<String, String> env, LocalDate today) throws SetupException {
        URI baseUrl = null;
        UUID provider = null;
        Set<String> allowed = new TreeSet<>();
        LocalDate arrival = defaultArrival(today);
        Path out = null;
        boolean dryRun = false;
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            switch (arg) {
                case "--dry-run" -> dryRun = true;
                case "--base-url", "--provider", "--allow-host", "--arrival", "--out" -> {
                    if (i + 1 >= args.length) {
                        throw new SetupException(2, arg + " needs a value");
                    }
                    String value = args[++i];
                    try {
                        switch (arg) {
                            case "--base-url" -> baseUrl = URI.create(value.endsWith("/") ? value : value + "/");
                            case "--provider" -> provider = UUID.fromString(value);
                            case "--allow-host" -> allowed.add(value.toLowerCase(Locale.ROOT));
                            case "--arrival" -> arrival = LocalDate.parse(value);
                            default -> out = Path.of(value);
                        }
                    } catch (IllegalArgumentException | DateTimeParseException e) {
                        throw new SetupException(2, arg + " " + value + " is not valid");
                    }
                }
                default -> throw new SetupException(2, "Unknown option " + arg + "\n" + usage());
            }
        }
        if (baseUrl == null || baseUrl.getHost() == null
                || !Set.of("http", "https").contains(String.valueOf(baseUrl.getScheme()))) {
            throw new SetupException(2, "--base-url must be an http or https URL\n" + usage());
        }
        if (arrival.isBefore(today)) {
            throw new SetupException(2, "--arrival " + arrival + " is in the past");
        }
        String token = env.getOrDefault(TOKEN_ENV, "").strip();
        if (token.isEmpty() && provider == null) {
            throw new SetupException(2, "Set " + TOKEN_ENV + " to a test provider's access token (Gateway), "
                    + "or pass --provider (a dev Gateway or the Room Service itself)");
        }
        // Java's HTTP client repeats a header value it refuses in its error, which would print the token.
        if (!token.chars().allMatch(c -> c > ' ' && c <= '~')) {
            throw new SetupException(2, TOKEN_ENV + " has a line break, a space or another character that an access"
                    + " token never has. Copy the token again, on one line");
        }
        return new Options(baseUrl, token.isEmpty() ? null : token, provider, Set.copyOf(allowed), arrival, out, dryRun);
    }

    static String usage() {
        return """
                Usage: setup-test-rooms.sh --base-url URL [--allow-host HOST] [--provider UUID] [--arrival YYYY-MM-DD]
                                           [--out FILE] [--dry-run]
                  The provider comes from %s (an access token, sent to the Gateway) or from --provider.
                  Writes go only to localhost, or to a HOST named with --allow-host as a disposable test environment.
                  The default arrival moves every week: pass --arrival for any run whose dates are shared with CP.
                """.formatted(TOKEN_ENV);
    }

    /** The first Monday at least 30 days after today, in Vietnam time. */
    static LocalDate defaultArrival(LocalDate today) {
        return today.plusDays(30).with(TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY));
    }

    static void checkDisposable(URI baseUrl, Set<String> allowedHosts) throws SetupException {
        // URI has no host for a name it cannot read, such as 127.0.0.256.
        String host = String.valueOf(baseUrl.getHost()).toLowerCase(Locale.ROOT);
        boolean loopback = host.equals("localhost") || LOOPBACK_IPV4.matcher(host).matches() || host.equals("[::1]");
        if (!loopback && !allowedHosts.contains(host)) {
            throw new SetupException(2, "Refusing to write to " + host + ". Pass --allow-host " + host
                    + " only if it is a disposable test environment, with a test provider account. "
                    + "--dry-run reads without writing.");
        }
    }

    private Result setUp() throws SetupException {
        log.println((options.dryRun() ? "DRY RUN  " : "TARGET   ") + options.baseUrl().getHost()
                + (options.dryRun() ? ": reads only" : ": disposable test environment"));
        Fixture branch = branch();
        Map<String, RoomFixture> rooms = new LinkedHashMap<>();
        for (RoomSpec spec : List.of(SINGLE, MULTI)) {
            rooms.put(spec.key(), new RoomFixture(room(branch.id(), spec), spec.quantity()));
        }
        List<Stay> stays = new ArrayList<>();
        for (StaySpec stay : STAYS) {
            LocalDate checkIn = options.arrival().plusDays(stay.offsetDays());
            stays.add(new Stay(stay.testCase(), stay.room().key(), rooms.get(stay.room().key()).fixture().id(),
                    checkIn, checkIn.plusDays(NIGHTS), stay.room().quantity()));
        }
        return new Result(options.baseUrl().getHost(), options.dryRun(), branch, rooms, List.copyOf(stays));
    }

    private Fixture branch() throws SetupException {
        List<JsonNode> found = new ArrayList<>();
        for (JsonNode branch : list("api/v1/branches")) {
            if (BRANCH.name().equals(branch.path("name").asText())
                    && BRANCH.cityCode().equals(branch.path("cityCode").asText())) {
                found.add(branch);
            }
        }
        if (found.size() > 1) {
            throw new SetupException(3, found.size() + " branches are named \"" + BRANCH.name()
                    + "\". " + WAY_OUT);
        }
        if (found.size() == 1) {
            return reused(BRANCH.name(), found.get(0).path("branchId"));
        }
        if (options.dryRun()) {
            return missing(BRANCH.name());
        }
        ObjectNode body = JSON.createObjectNode()
                .put("name", BRANCH.name()).put("addressLine", BRANCH.addressLine())
                .put("cityCode", BRANCH.cityCode()).put("postcode", BRANCH.postcode());
        return created(BRANCH.name(), call("POST", "api/v1/branches", body, 201).path("branchId"));
    }

    private Fixture room(UUID branchId, RoomSpec spec) throws SetupException {
        if (branchId == null) {
            return missing(spec.name());
        }
        String path = "api/v1/branches/" + branchId + "/rooms";
        List<JsonNode> found = new ArrayList<>();
        for (JsonNode room : list(path)) {
            if (spec.name().equals(room.path("name").asText())) {
                found.add(room);
            }
        }
        if (found.size() > 1) {
            throw new SetupException(3, found.size() + " rooms are named \"" + spec.name()
                    + "\". " + WAY_OUT);
        }
        if (found.size() == 1) {
            JsonNode room = found.get(0);
            List<String> drift = drift(room, spec);
            if (!drift.isEmpty()) {
                throw new SetupException(3, "Room \"" + spec.name() + "\" " + room.path("roomId").asText()
                        + " differs from the fixture (" + String.join(", ", drift) + "). " + WAY_OUT);
            }
            return reused(spec.name(), room.path("roomId"));
        }
        if (options.dryRun()) {
            return missing(spec.name());
        }
        ObjectNode body = JSON.createObjectNode()
                .put("name", spec.name()).put("description", MARKER).put("roomType", RoomSpec.ROOM_TYPE)
                .put("maxGuests", RoomSpec.MAX_GUESTS).put("quantity", spec.quantity())
                .put("pricePerNightMinor", spec.pricePerNightMinor()).put("bookable", true);
        return created(spec.name(), call("POST", path, body, 201).path("roomId"));
    }

    /** What makes the room's availability different from the one the test cases expect. */
    static List<String> drift(JsonNode room, RoomSpec spec) {
        List<String> drift = new ArrayList<>();
        if (room.path("quantity").asInt() != spec.quantity()) {
            drift.add("quantity " + room.path("quantity").asInt() + ", expected " + spec.quantity());
        }
        String currency = room.at("/pricePerNight/currency").asText();
        if (!CURRENCY.equals(currency)) {
            drift.add("currency " + currency + ", expected " + CURRENCY);
        }
        if (!room.path("bookable").asBoolean()) {
            drift.add("not bookable");
        }
        if (room.path("maxGuests").asInt() != RoomSpec.MAX_GUESTS) {
            drift.add("maxGuests " + room.path("maxGuests").asInt() + ", expected " + RoomSpec.MAX_GUESTS);
        }
        for (String limit : List.of("availableFrom", "availableUntil")) {
            if (!room.path(limit).isNull() && !room.path(limit).isMissingNode()) {
                drift.add(limit + " " + room.path(limit).asText() + ", expected none");
            }
        }
        return drift;
    }

    private Fixture reused(String name, JsonNode id) {
        log.println("REUSED   " + name + " " + id.asText());
        return new Fixture(name, UUID.fromString(id.asText()), false);
    }

    private Fixture created(String name, JsonNode id) {
        log.println("CREATED  " + name + " " + id.asText());
        return new Fixture(name, UUID.fromString(id.asText()), true);
    }

    private Fixture missing(String name) {
        log.println("MISSING  " + name + ": a real run would create it");
        return new Fixture(name, null, false);
    }

    /** A GET that must answer a JSON list, so a wrong URL (an HTML page, for example) is not read as "no fixtures". */
    private JsonNode list(String path) throws SetupException {
        JsonNode json = call("GET", path, null, 200);
        if (!json.isArray()) {
            throw new SetupException(1, "GET /" + path + " did not answer a JSON list. Check that --base-url is the"
                    + " Gateway or the Room Service");
        }
        return json;
    }

    private JsonNode call(String method, String path, JsonNode body, int expected) throws SetupException {
        HttpRequest.Builder request = HttpRequest.newBuilder(options.baseUrl().resolve(path))
                .timeout(Duration.ofSeconds(20)).header("Accept", "application/json");
        if (options.token() != null) {
            request.header("Authorization", "Bearer " + options.token());
        }
        if (options.provider() != null) {
            request.header("X-Provider-Id", options.provider().toString());
        }
        if (body == null) {
            request.GET();
        } else {
            request.header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString()));
        }
        HttpResponse<String> response;
        try {
            response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new SetupException(1, method + " /" + path + " failed: " + e.getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SetupException(1, method + " /" + path + " was interrupted");
        }
        JsonNode json;
        try {
            json = response.body().isBlank() ? JSON.nullNode() : JSON.readTree(response.body());
        } catch (IOException e) {
            json = JSON.nullNode();
        }
        if (response.statusCode() != expected) {
            String code = json.at("/error/code").asText("");
            throw new SetupException(1, method + " /" + path + " answered " + response.statusCode()
                    + (code.isEmpty() ? "" : " " + code + ": " + json.at("/error/message").asText()));
        }
        return json;
    }

    private static void write(Path out, Result result) throws SetupException {
        ObjectNode root = JSON.createObjectNode().put("fixture", "M2-49a test rooms")
                .put("writtenAt", Instant.now().toString()).put("host", result.host()).put("dryRun", result.dryRun());
        root.putObject("branch").put("name", result.branch().name())
                .put("branchId", String.valueOf(result.branch().id())).put("cityCode", BRANCH.cityCode());
        ObjectNode rooms = root.putObject("rooms");
        result.rooms().forEach((key, room) -> rooms.putObject(key).put("name", room.fixture().name())
                .put("roomId", String.valueOf(room.fixture().id())).put("quantity", room.quantity()));
        var stays = root.putArray("stays");
        for (Stay stay : result.stays()) {
            stays.addObject().put("case", stay.testCase()).put("room", stay.roomKey())
                    .put("roomId", String.valueOf(stay.roomId())).put("checkIn", stay.checkIn().toString())
                    .put("checkOut", stay.checkOut().toString()).put("quantity", 1)
                    .put("availableBefore", stay.available());
        }
        try {
            if (out.getParent() != null) {
                Files.createDirectories(out.getParent());
            }
            Files.writeString(out, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(root) + "\n");
        } catch (IOException e) {
            throw new SetupException(1, "Could not write " + out + ": " + e.getMessage());
        }
    }

    /** A Markdown table to paste into the joint checkout record and send to CP. */
    static String summary(Result result) {
        StringBuilder text = new StringBuilder("\n| Case | Room | Room ID | Check-in | Check-out | Free before the case |\n")
                .append("|---|---|---|---|---|---|\n");
        for (Stay stay : result.stays()) {
            text.append("| %s | %s | `%s` | %s | %s | %d of %d |%n".formatted(stay.testCase(), stay.roomKey(),
                    stay.roomId(), stay.checkIn(), stay.checkOut(), stay.available(), stay.available()));
        }
        return text.toString();
    }
}
