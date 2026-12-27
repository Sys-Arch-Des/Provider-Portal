package com.roomscanner.pp.booking;

import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.roomscanner.pp.booking.room.RoomSnapshotProjector;
import com.roomscanner.pp.booking.room.RoomUpserted;
import com.roomscanner.pp.booking.shard.ShardRouter;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.kafka.KafkaContainer;

/**
 * M2-48b (#155): the four cases of the joint checkout with Team 14 (Customer-Portal #62), rehearsed against the whole
 * Booking service over a real Kafka. The test plays CP, CP-04 and the Discount Service with the saved messages in
 * {@code src/test/resources/joint-checkout}. It is a simulation and never counts as the live run.
 *
 * <p>It writes a redacted record to {@code target/joint-checkout/rehearsal.md}. All IDs in it are made up by the run.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class JointCheckoutRehearsalTest extends BookingDatabasesTestSupport {

    private record Message(String topic, String key, JsonNode envelope) {}

    private static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.1.1");
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int PARTITIONS = 3;
    private static final String ZONE = "Asia/Ho_Chi_Minh";
    /** The service refuses a past check-in, so the stay is always ahead. */
    private static final LocalDate ARRIVAL = LocalDate.now().plusDays(30);
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{(\\w+)}}");

    /** What PP answered, by {@code correlationId/attempt}. */
    private static final Map<String, List<Message>> REPLIES = new ConcurrentHashMap<>();
    /** CP-01 events, by {@code bookingId}. */
    private static final Map<String, List<Message>> OUTCOMES = new ConcurrentHashMap<>();
    private static final List<String> RECORD = new CopyOnWriteArrayList<>();

    private static KafkaProducer<String, String> producer;
    private static Thread cp;
    private static volatile boolean running = true;
    private static ConfigurableApplicationContext booking;

    private final JdbcTemplate shard = DATABASES_UNDER_TEST.shard(SHARD_1);
    private final String run = UUID.randomUUID().toString().substring(0, 8);

    @BeforeAll
    static void start() throws Exception {
        KAFKA.start();
        try (Admin admin = Admin.create(Map.of("bootstrap.servers", KAFKA.getBootstrapServers()))) {
            admin.createTopics(List.of("rs.pp.booking.request", "rs.pp.booking.response", "rs.pp.booking.outcome",
                    "rs.cp.customer.request", "rs.cp.customer.response", "pp.discount.request", "pp.discount.response",
                    "pp.room.events").stream().map(name -> new NewTopic(name, PARTITIONS, (short) 1)).toList()).all().get();
        }
        emptyAllTables(); // the outbox may hold rows of another test class
        producer = new KafkaProducer<>(Map.of("bootstrap.servers", KAFKA.getBootstrapServers()),
                new StringSerializer(), new StringSerializer());
        cp = Thread.ofPlatform().daemon().name("cp-and-partners").start(JointCheckoutRehearsalTest::playCp);
        booking = startService(KAFKA.getBootstrapServers());
        // Returns once Booking answers, so no case waits for the start-up.
        var probe = values("probe", "c-probe", UUID.randomUUID());
        send("pp-08-quote.request.json", probe.get("quoteRequestId"), probe);
        reply("quote-" + probe.get("quoteRequestId"), 1, Duration.ofSeconds(60));
    }

    @AfterAll
    static void stop() throws Exception {
        booking.close();
        running = false;
        cp.join(5_000);
        producer.close();
        KAFKA.stop();
        writeRecord();
    }

    @BeforeEach
    void empty() {
        emptyAllTables();
    }

    // ---- The four cases of Customer-Portal #62

    /** Case 1: quote, pay, the receptionist approves, CP gets CP-01. */
    @Test
    @Order(1)
    void happyPath() throws Exception {
        String name = "1. Happy path";
        var v = values("happy-" + run, "c-happy-" + run, addRoom(2));

        quote(name, v);
        pay(name, v, 1, 1);
        assertThat(approve(v.get("providerId"), v.get("bookingId"))).isEqualTo(200);
        outcome(name, v, 2);

        assertThat(shard.queryForObject("SELECT hold_status FROM booking_quote", String.class)).isEqualTo("CONVERTED");
        assertThat(shard.queryForObject("SELECT status FROM booking", String.class)).isEqualTo("APPROVED");
        assertInventory(0, 1);
        assertThat(count("payment")).isOne();
    }

    /** Case 2: the first PayPal attempt is declined in CP; the retry (HTTP-30) pays the same order and quote. */
    @Test
    @Order(2)
    void declinedPaymentThenRetry() {
        String name = "2. Declined, then retry";
        var v = values("retry-" + run, "c-retry-" + run, addRoom(2));
        quote(name, v);

        // The declined attempt stays in CP: no PP-04 and no PP-10 reach PP, so the hold must still be there.
        assertThat(shard.queryForObject("SELECT hold_status FROM booking_quote", String.class)).isEqualTo("HELD");
        assertInventory(1, 0);
        row(name, "Attempt 1 declined at PayPal (CP only)", "none", "-", "hold stays HELD, nothing sent to PP",
                "hold HELD, 1 held per night", true);

        pay(name, v, 1, 2);

        assertThat(shard.queryForObject("SELECT cp_payment_id FROM payment", String.class)).isEqualTo(v.get("cpPaymentId"));
        assertThat(count("booking")).isOne();
        assertInventory(0, 1);
    }

    /** Case 3: two customers quote the last room at the same time. */
    @Test
    @Order(3)
    void lastRoomRace() {
        String name = "3. Last-room race";
        UUID room = addRoom(1);
        var a = values("race-a-" + run, "c-race-a-" + run, room);
        var b = values("race-b-" + run, "c-race-b-" + run, room);
        send("pp-08-quote.request.json", a.get("quoteRequestId"), a);
        send("pp-08-quote.request.json", b.get("quoteRequestId"), b);

        JsonNode first = reply("quote-" + a.get("quoteRequestId"), 1).envelope();
        JsonNode second = reply("quote-" + b.get("quoteRequestId"), 1).envelope();
        boolean aWon = first.at("/payload/data").isObject();
        var winner = aWon ? a : b;
        var loser = aWon ? b : a;

        expect(name, "PP-08 " + winner.get("customerId"), "pp-08-held.json", winner, aWon ? first : second);
        expect(name, "PP-08 " + loser.get("customerId"), "pp-08-room-not-available.json", loser, aWon ? second : first);
        assertThat(count("booking_quote")).isOne();
        assertInventory(1, 0);
    }

    /** Case 4: PP commits PP-04 but CP never reads the reply; CP resends, then asks with PP-06b. */
    @Test
    @Order(4)
    void lostOrderReply() {
        String name = "4. Lost PP-04 reply";
        var v = values("lost-" + run, "c-lost-" + run, addRoom(2));
        quote(name, v);

        send("pp-04-order.request.json", v.get("orderId"), withPayment(v, 1, 1));
        JsonNode lost = reply("order-" + v.get("orderId"), 1).envelope();
        boolean accepted = lost.at("/payload/data/orderDecision").asText().equals("ACCEPTED");
        row(name, "PP-04 attempt 1, payment attempt 1 (reply lost by CP)", "booking.create.response",
                "order-" + v.get("orderId"), "ACCEPTED, stored", summary(lost), accepted);
        assertThat(accepted).as("the decision CP never reads").isTrue();
        v.put("bookingId", lost.at("/payload/data/bookingId").asText());

        pay(name, v, 2, 1);
        assertThat(reply("order-" + v.get("orderId"), 2).envelope().path("payload")).isEqualTo(lost.path("payload"));
        lookUp(name, v);

        assertThat(count("booking")).isOne();
        assertThat(count("payment")).isOne();
        assertInventory(0, 1);
    }

    // ---- CP's side of each step

    private void quote(String name, Map<String, String> v) {
        send("pp-08-quote.request.json", v.get("quoteRequestId"), v);
        JsonNode reply = reply("quote-" + v.get("quoteRequestId"), 1).envelope();
        expect(name, "PP-08 quote", "pp-08-held.json", v, reply);
        JsonNode quote = reply.at("/payload/data");
        v.put("quoteId", quote.path("quoteId").asText());
        v.put("providerId", quote.path("providerId").asText());
        v.put("branchId", quote.path("branchId").asText());
        v.put("membership", quote.path("membership").asText());
        v.put("totalAmount", quote.path("totalAmount").toString());
    }

    private void pay(String name, Map<String, String> v, int attempt, int paymentAttempt) {
        var withPayment = withPayment(v, attempt, paymentAttempt);
        send("pp-04-order.request.json", v.get("orderId"), withPayment);
        JsonNode reply = reply("order-" + v.get("orderId"), attempt).envelope();
        expect(name, "PP-04 attempt " + attempt + ", payment attempt " + paymentAttempt, "pp-04-accepted.json",
                withPayment, reply);
        v.put("bookingId", reply.at("/payload/data/bookingId").asText());
    }

    /** A resend ({@code attempt} + 1) has the same body; only a new payment attempt changes the payment fields. */
    private static Map<String, String> withPayment(Map<String, String> v, int attempt, int paymentAttempt) {
        v.put("attempt", Integer.toString(attempt));
        String payment = "pay-" + v.get("orderId") + "-" + paymentAttempt;
        if (!payment.equals(v.get("cpPaymentId"))) v.put("paidAt", Instant.now().toString());
        v.put("cpPaymentId", payment);
        v.put("captureReference", "capture-" + v.get("orderId") + "-" + paymentAttempt);
        return v;
    }

    private void lookUp(String name, Map<String, String> v) {
        v.put("correlationId", "lookup-" + v.get("orderId"));
        send("pp-06b-lookup.request.json", v.get("orderId"), v);
        expect(name, "PP-06b lookup", "pp-06b-accepted.json", v, reply(v.get("correlationId"), 1).envelope());
    }

    private void outcome(String name, Map<String, String> v, int version) {
        JsonNode event = Awaitility.await("CP-01 v" + version).atMost(Duration.ofSeconds(20)).pollInterval(50, MILLISECONDS)
                .until(() -> OUTCOMES.getOrDefault(v.get("bookingId"), List.of()).stream().map(Message::envelope)
                        .filter(e -> e.at("/payload/reservationVersion").asInt() == version).findFirst(),
                        java.util.Optional::isPresent).orElseThrow();
        expect(name, "CP-01 after approval", "cp-01-approved.json", v, event);
    }

    private static int approve(String provider, String bookingId) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://localhost:%s/api/v1/bookings/%s/approve"
                        .formatted(booking.getEnvironment().getProperty("local.server.port"), bookingId)))
                .header("X-Provider-Id", provider).POST(HttpRequest.BodyPublishers.noBody()).build();
        try (var http = HttpClient.newHttpClient()) {
            return http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
        }
    }

    // ---- Saved messages

    private static Map<String, String> values(String id, String customer, UUID room) {
        var v = new HashMap<String, String>();
        v.put("quoteRequestId", "qr-" + id);
        v.put("orderId", "o-" + id);
        v.put("customerId", customer);
        v.put("roomId", room.toString());
        v.put("checkIn", ARRIVAL.toString());
        v.put("checkOut", ARRIVAL.plusDays(2).toString());
        v.put("attempt", "1");
        return v;
    }

    private static String fill(String file, Map<String, String> v) {
        String text;
        try (InputStream in = JointCheckoutRehearsalTest.class.getResourceAsStream("/joint-checkout/" + file)) {
            if (in == null) throw new IllegalArgumentException("No saved message " + file);
            text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        var values = new HashMap<>(v);
        values.putIfAbsent("messageId", UUID.randomUUID().toString());
        values.putIfAbsent("now", Instant.now().toString());
        Matcher m = PLACEHOLDER.matcher(text);
        var out = new StringBuilder();
        while (m.find()) {
            String value = values.get(m.group(1));
            if (value == null) throw new IllegalArgumentException(file + " needs {{" + m.group(1) + "}}");
            m.appendReplacement(out, Matcher.quoteReplacement(value));
        }
        return m.appendTail(out).toString();
    }

    private static String folder(String file) {
        return file.endsWith(".request.json") ? "cp/" : file.endsWith(".response.json") ? "partners/" : "expected/";
    }

    private static void send(String file, String key, Map<String, String> v) {
        var values = new HashMap<>(v);
        values.put("messageId", UUID.randomUUID().toString()); // a resend is a new message (contract §1.2)
        producer.send(new ProducerRecord<>("rs.pp.booking.request", key, fill(folder(file) + file, values)));
        producer.flush();
    }

    /** Checks the reply against the saved one and adds the step to the record. */
    private static void expect(String name, String step, String file, Map<String, String> v, JsonNode actual) {
        JsonNode expected;
        try {
            expected = JSON.readTree(fill(folder(file) + file, v));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        var problems = new ArrayList<String>();
        compare(expected, actual, "", problems);
        row(name, step, expected.path("type").asText(), actual.path("correlationId").asText("-"),
                file.replace(".json", ""), summary(actual), problems.isEmpty());
        assertThat(problems).as("%s: %s differs from %s", name, step, file).isEmpty();
    }

    /** {@code "*"} accepts any value that is present and not null. Numbers compare by value. */
    private static void compare(JsonNode expected, JsonNode actual, String path, List<String> problems) {
        if (expected.isTextual() && expected.asText().equals("*")) {
            if (actual.isMissingNode() || actual.isNull()) problems.add(path + " is missing");
        } else if (expected.isObject()) {
            if (!actual.isObject()) {
                problems.add(path + " is " + actual + ", not an object");
                return;
            }
            for (var field : expected.properties()) {
                compare(field.getValue(), actual.path(field.getKey()), path + "/" + field.getKey(), problems);
            }
        } else if (expected.isNumber() && actual.isNumber()) {
            if (expected.decimalValue().compareTo(actual.decimalValue()) != 0) problems.add(path + " is " + actual);
        } else if (!expected.equals(actual)) {
            problems.add(path + " is " + actual + ", expected " + expected);
        }
    }

    private static String summary(JsonNode envelope) {
        JsonNode p = envelope.path("payload");
        if (p.has("error")) return "error " + p.at("/error/code").asText();
        if (p.has("status")) return p.path("status").asText() + " v" + p.path("reservationVersion").asInt();
        JsonNode d = p.path("data");
        if (d.has("inventoryHoldStatus")) return d.path("inventoryHoldStatus").asText();
        if (d.has("bookingStatus")) return d.path("orderDecision").asText() + ", " + d.path("bookingStatus").asText()
                + " v" + d.path("reservationVersion").asInt();
        return d.path("orderDecision").asText("?");
    }

    // ---- CP's reply consumer, CP-04 and the Discount Service

    private static void playCp() {
        try (var consumer = new KafkaConsumer<>(Map.<String, Object>of(
                "bootstrap.servers", KAFKA.getBootstrapServers(), "auto.offset.reset", "earliest"),
                new StringDeserializer(), new StringDeserializer())) {
            var partitions = new ArrayList<TopicPartition>(); // assigned by hand: no group join, nothing missed
            for (String topic : List.of("rs.pp.booking.response", "rs.pp.booking.outcome", "rs.cp.customer.request",
                    "pp.discount.request")) {
                for (int n = 0; n < PARTITIONS; n++) partitions.add(new TopicPartition(topic, n));
            }
            consumer.assign(partitions);
            while (running) {
                for (var record : consumer.poll(Duration.ofMillis(50))) {
                    JsonNode envelope = JSON.readTree(record.value());
                    var message = new Message(record.topic(), record.key(), envelope);
                    switch (record.topic()) {
                        case "rs.cp.customer.request" -> answer("rs.cp.customer.response", "membership.get.response",
                                record, envelope, "cp-04-membership.response.json");
                        case "pp.discount.request" -> answer("pp.discount.response", "discount.quote.response",
                                record, envelope, "discount.response.json");
                        case "rs.pp.booking.outcome" -> OUTCOMES.computeIfAbsent(record.key(),
                                k -> new CopyOnWriteArrayList<>()).add(message);
                        default -> REPLIES.computeIfAbsent(envelope.path("correlationId").asText() + "/"
                                + envelope.path("attempt").asInt(), k -> new CopyOnWriteArrayList<>()).add(message);
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void answer(String topic, String type, ConsumerRecord<String, String> record, JsonNode request,
                               String file) {
        JsonNode asked = request.path("payload");
        var v = Map.of("customerId", asked.path("customerId").asText(), "roomId", asked.path("roomId").asText(),
                "providerId", asked.path("providerId").asText());
        producer.send(new ProducerRecord<>(topic, record.key(), """
                {"messageId": "%s", "correlationId": "%s", "type": "%s", "timestamp": "%s", "attempt": %d,
                 "payload": {"data": %s}}
                """.formatted(UUID.randomUUID(), request.path("correlationId").asText(), type, Instant.now(),
                request.path("attempt").asInt(), fill("partners/" + file, v))));
    }

    private static Message reply(String correlationId, int attempt) {
        return reply(correlationId, attempt, Duration.ofSeconds(10));
    }

    private static Message reply(String correlationId, int attempt, Duration limit) {
        String id = correlationId + "/" + attempt;
        return Awaitility.await(id).atMost(limit).pollInterval(20, MILLISECONDS)
                .until(() -> REPLIES.getOrDefault(id, List.of()), found -> !found.isEmpty()).getFirst();
    }

    // ---- PP's state and the record

    private static UUID addRoom(int quantity) {
        UUID id = UUID.randomUUID();
        new RoomSnapshotProjector(DATABASES_UNDER_TEST, new ShardRouter(DATABASES_UNDER_TEST))
                .apply(new RoomUpserted(id, UUID.randomUUID(), UUID.randomUUID(), "Double", "ACTIVE", true, null, null,
                        quantity, 2, new RoomUpserted.Money(6667L, "USD"), ZONE, 1L));
        return id;
    }

    private int count(String table) {
        return shard.queryForObject("SELECT count(*) FROM " + table, Integer.class);
    }

    private void assertInventory(int held, int reserved) {
        assertThat(shard.queryForList("SELECT held_quantity FROM room_inventory_day ORDER BY stay_date", Integer.class))
                .containsExactly(held, held);
        assertThat(shard.queryForList("SELECT reserved_quantity FROM room_inventory_day ORDER BY stay_date", Integer.class))
                .containsExactly(reserved, reserved);
    }

    private static void row(String name, String step, String type, String correlationId, String expected, String actual,
                            boolean passed) {
        RECORD.add("| %s | %s | `%s` | `%s` | %s | %s | %s |".formatted(name, step, type, correlationId, expected, actual,
                passed ? "PASS" : "FAIL"));
    }

    private static void writeRecord() throws IOException {
        var lines = new ArrayList<>(List.of(
                "# Joint checkout rehearsal (simulation, not the live run)",
                "",
                "- **When:** " + DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm 'Vietnam time'")
                        .format(Instant.now().atZone(ZoneId.of(ZONE))),
                "- **PP build:** " + ppBuild(),
                "- **CP:** played by `JointCheckoutRehearsalTest` with the saved messages in",
                "  `src/test/resources/joint-checkout`. CP-04 and the Discount Service are saved answers.",
                "  PayPal is not used.",
                "- **Kafka and databases:** disposable containers. All IDs were made up by this run.",
                "",
                "| Case | Step | Message | Correlation | Expected | Actual | Result |",
                "|---|---|---|---|---|---|---|"));
        lines.addAll(RECORD);
        Path file = Path.of("target", "joint-checkout", "rehearsal.md");
        Files.createDirectories(file.getParent());
        Files.write(file, lines);
    }

    /** The commit under test, and whether the working tree had changes. */
    private static String ppBuild() {
        try {
            String commit = git("rev-parse", "--short", "HEAD");
            if (commit.isEmpty()) return "unknown";
            return "`" + commit + "`" + (git("status", "--porcelain").isEmpty() ? "" : " with local changes");
        } catch (IOException e) {
            return "unknown";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "unknown";
        }
    }

    private static String git(String... args) throws IOException, InterruptedException {
        var command = new ArrayList<>(List.of("git"));
        command.addAll(List.of(args));
        Process p = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
        return p.waitFor() == 0 ? out : "";
    }
}
