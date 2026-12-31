package com.roomscanner.pp.booking.quote;

import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.roomscanner.pp.booking.BookingDatabasesTestSupport;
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
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.kafka.KafkaContainer;

/**
 * PP-08, PP-04, PP-05, PP-06a, PP-06b and PP-10 over a real Kafka: the whole Booking service, asked only through its
 * request topic. The test plays CP and the Discount Service and writes the contract's JSON by hand, so a wrong topic,
 * type or field on our side is not mirrored.
 * It starts the service itself because one test stops it in the middle of a quote.
 */
class QuoteKafkaTest extends BookingDatabasesTestSupport {

    private record Answer(String topic, String key, JsonNode envelope, long arrivedAt) {
        String error() {
            return envelope.at("/payload/error/code").asText();
        }
    }

    private static final Duration CP_LIMIT = Duration.ofSeconds(5); // D1
    private static final int PARTITIONS = 3;
    private static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.1.1");
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final UUID PACKAGE = UUID.randomUUID();
    /** The service runs on the real clock and refuses a past check-in, so a fixed date would fail one day. */
    private static final LocalDate ARRIVAL = LocalDate.now().plusDays(30);

    /** What Booking answered, by {@code correlationId/attempt}. */
    private static final Map<String, List<Answer>> ANSWERS = new ConcurrentHashMap<>();
    private static final List<String> MEMBERSHIP_REQUESTS = new CopyOnWriteArrayList<>();
    private static final List<String> ROOMS_WITH_A_PACKAGE = new CopyOnWriteArrayList<>();

    private static KafkaProducer<String, String> producer;
    private static Thread partners;
    private static volatile boolean running = true;
    private static ConfigurableApplicationContext booking;

    private final JdbcTemplate shard = DATABASES_UNDER_TEST.shard(SHARD_1);
    private final UUID room = UUID.randomUUID();

    @BeforeAll
    static void start() throws Exception {
        KAFKA.start();
        try (Admin admin = Admin.create(Map.of("bootstrap.servers", KAFKA.getBootstrapServers()))) {
            admin.createTopics(List.of(topic("rs.pp.booking.request"), topic("rs.pp.booking.response"),
                    topic("rs.cp.customer.request"), topic("rs.cp.customer.response"),
                    topic("pp.discount.request"), topic("pp.discount.response"), topic("pp.room.events"))).all().get();
        }
        producer = new KafkaProducer<>(Map.of("bootstrap.servers", KAFKA.getBootstrapServers()),
                new StringSerializer(), new StringSerializer());
        partners = Thread.ofPlatform().daemon().name("fake-partners").start(QuoteKafkaTest::playPartners);
        booking = startBooking();
    }

    @AfterAll
    static void stop() throws InterruptedException {
        booking.close();
        running = false;
        partners.join(5_000);
        producer.close();
        KAFKA.stop();
    }

    @BeforeEach
    void aRoomForTwoGuests() {
        emptyAllTables();
        addRoom(room); // the first branch goes to shard 1
    }

    private static void addRoom(UUID id) {
        new RoomSnapshotProjector(DATABASES_UNDER_TEST, new ShardRouter(DATABASES_UNDER_TEST))
                .apply(new RoomUpserted(id, UUID.randomUUID(), UUID.randomUUID(), "Double", "ACTIVE", true,
                        null, null, 50, 2, new RoomUpserted.Money(6667L, "USD"), "America/New_York", 1L));
    }

    private static NewTopic topic(String name) {
        return new NewTopic(name, PARTITIONS, (short) 1);
    }

    /** Returns once Booking answers a request, so no test measures the start-up. */
    private static ConfigurableApplicationContext startBooking() {
        var started = startService(KAFKA.getBootstrapServers());
        String probe = "probe-" + UUID.randomUUID();
        send(probe, 1, "c-standard", UUID.randomUUID().toString());
        answer(probe, 1, Duration.ofSeconds(30));
        return started;
    }

    // ---- CP, the asker

    /** Returns the time of sending. */
    private static long send(String quoteRequestId, int attempt, String customer, String roomId) {
        long now = System.nanoTime();
        producer.send(new ProducerRecord<>("rs.pp.booking.request", quoteRequestId, """
                {"messageId": "%s", "correlationId": "quote-%s", "type": "booking.quote.request",
                 "timestamp": "2026-12-22T02:00:00Z", "attempt": %d, "payload": {
                 "quoteRequestId": "%s", "customerId": "%s", "platformId": "platform-14", "roomId": "%s",
                 "checkIn": "%s", "checkOut": "%s", "quantity": 1, "adults": 2, "children": 0}}
                """.formatted(UUID.randomUUID(), quoteRequestId, attempt, quoteRequestId, customer, roomId,
                ARRIVAL, ARRIVAL.plusDays(2))));
        producer.flush();
        return now;
    }

    private static Answer answer(String quoteRequestId, int attempt) {
        return answer(quoteRequestId, attempt, Duration.ofSeconds(10));
    }

    private static Answer answer(String quoteRequestId, int attempt, Duration limit) {
        return answerTo("quote-" + quoteRequestId, attempt, limit);
    }

    private static Answer answerTo(String correlationId, int attempt, Duration limit) {
        String id = correlationId + "/" + attempt;
        return Awaitility.await(id).atMost(limit).pollInterval(20, MILLISECONDS)
                .until(() -> ANSWERS.getOrDefault(id, List.of()), found -> !found.isEmpty()).getFirst();
    }

    private static JsonNode quote(String quoteRequestId, String customer, UUID roomId) {
        send(quoteRequestId, 1, customer, roomId.toString());
        JsonNode quote = answer(quoteRequestId, 1).envelope().at("/payload/data");
        assertThat(quote.path("quoteId").asText()).isNotEmpty();
        return quote;
    }

    /** PP-04 for a verified PayPal payment of the quoted total. Returns the time of sending. */
    private static long pay(JsonNode quote, String orderId, int attempt, String customer) {
        long now = System.nanoTime();
        String total = quote.path("totalAmount").toString();
        producer.send(new ProducerRecord<>("rs.pp.booking.request", orderId, """
                {"messageId": "%s", "correlationId": "order-%s", "type": "booking.create.request",
                 "timestamp": "2026-12-22T02:03:00Z", "attempt": %d, "payload": {
                 "orderId": "%s", "quoteId": %s, "quoteRequestId": %s, "customerId": "%s",
                 "customerName": "Example Customer", "customerEmail": "customer@example.com",
                 "platformId": "platform-14", "providerId": %s, "branchId": %s, "roomId": %s, "membership": %s,
                 "checkIn": "%s", "checkOut": "%s", "quantity": 1, "adults": 2, "children": 0, "totalAmount": %s,
                 "paymentProvider": "PAYPAL", "cpPaymentId": "pay-%s", "paymentStatus": "SUCCEEDED",
                 "captureReference": "capture-%s", "merchantReference": "%s", "baseAmount": %s, "gatewayAmount": %s,
                 "fxQuoteId": null, "fxRate": null, "paidAt": "2026-12-22T02:02:59Z", "idempotencyKey": "booking-%s-v1"}}
                """.formatted(UUID.randomUUID(), orderId, attempt, orderId, quote.path("quoteId"),
                quote.path("quoteRequestId"), customer, quote.path("providerId"), quote.path("branchId"),
                quote.path("roomId"), quote.path("membership"), ARRIVAL, ARRIVAL.plusDays(2), total,
                orderId, orderId, orderId, total, total, orderId)));
        producer.flush();
        return now;
    }

    private static Answer decision(String orderId, int attempt) {
        return answerTo("order-" + orderId, attempt, Duration.ofSeconds(10));
    }

    private static Duration time(long sentAt, Answer answer) {
        return Duration.ofNanos(answer.arrivedAt() - sentAt);
    }

    // ---- CP-04, the Discount Service and CP's reply consumer

    private static void playPartners() {
        try (var consumer = new KafkaConsumer<>(Map.<String, Object>of(
                "bootstrap.servers", KAFKA.getBootstrapServers(), "auto.offset.reset", "earliest"),
                new StringDeserializer(), new StringDeserializer())) {
            // Assigned by hand: no group join, so nothing is missed.
            var partitions = new ArrayList<TopicPartition>();
            for (String topic : List.of("rs.pp.booking.response", "rs.cp.customer.request", "pp.discount.request")) {
                for (int n = 0; n < PARTITIONS; n++) {
                    partitions.add(new TopicPartition(topic, n));
                }
            }
            consumer.assign(partitions);
            while (running) {
                for (var record : consumer.poll(Duration.ofMillis(50))) {
                    JsonNode envelope = JSON.readTree(record.value());
                    switch (record.topic()) {
                        case "rs.cp.customer.request" -> answerMembership(record, envelope);
                        case "pp.discount.request" -> answerDiscount(record, envelope);
                        default -> ANSWERS.computeIfAbsent(envelope.path("correlationId").asText() + "/"
                                + envelope.path("attempt").asInt(), id -> new CopyOnWriteArrayList<>())
                                .add(new Answer(record.topic(), record.key(), envelope, System.nanoTime()));
                    }
                }
            }
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private static void answerMembership(ConsumerRecord<String, String> record, JsonNode request) {
        String customer = request.at("/payload/customerId").asText();
        MEMBERSHIP_REQUESTS.add(customer);
        if (customer.startsWith("c-silent")) {
            return;
        }
        boolean premium = customer.startsWith("c-premium");
        Runnable reply = () -> reply("rs.cp.customer.response", "membership.get.response", record, request, """
                {"customerId": "%s", "membership": "%s", "premiumUntil": %s}
                """.formatted(customer, premium ? "PREMIUM" : "STANDARD", premium ? "\"2099-11-27T02:00:00Z\"" : "null"));
        if (customer.startsWith("c-slow")) {
            CompletableFuture.delayedExecutor(1, java.util.concurrent.TimeUnit.SECONDS).execute(reply);
        } else {
            reply.run();
        }
    }

    private static void answerDiscount(ConsumerRecord<String, String> record, JsonNode request) {
        boolean hasPackage = ROOMS_WITH_A_PACKAGE.contains(request.at("/payload/roomId").asText());
        reply("pp.discount.response", "discount.quote.response", record, request, """
                {"roomId": %s, "providerId": %s, "discountPackageId": %s, "discountPercent": %s}
                """.formatted(request.at("/payload/roomId"), request.at("/payload/providerId"),
                hasPackage ? "\"" + PACKAGE + "\"" : "null", hasPackage ? "10.00" : "0"));
    }

    private static void reply(String topic, String type, ConsumerRecord<String, String> record, JsonNode request, String data) {
        producer.send(new ProducerRecord<>(topic, record.key(), """
                {"messageId": "%s", "correlationId": "%s", "type": "%s", "timestamp": "2026-12-22T02:00:00Z",
                 "attempt": %d, "payload": {"data": %s}}
                """.formatted(UUID.randomUUID(), request.path("correlationId").asText(), type,
                request.path("attempt").asInt(), data)));
    }

    private int count(String table) {
        return shard.queryForObject("SELECT count(*) FROM " + table, Integer.class);
    }

    private void assertOneHoldOfTwoNights() {
        assertThat(count("booking_quote")).isOne();
        assertThat(count("quote_hold_night")).isEqualTo(2);
        assertThat(shard.queryForList("SELECT held_quantity FROM room_inventory_day", Integer.class)).containsExactly(1, 1);
    }

    @Test
    void anEligiblePremiumGetsTheContractExample() {
        ROOMS_WITH_A_PACKAGE.add(room.toString());
        send("qr-premium", 1, "c-premium", room.toString());

        Answer answer = answer("qr-premium", 1);

        assertThat(answer.topic()).isEqualTo("rs.pp.booking.response");
        assertThat(answer.key()).isEqualTo("qr-premium");
        assertThat(answer.envelope().path("correlationId").asText()).isEqualTo("quote-qr-premium");
        assertThat(answer.envelope().path("type").asText()).isEqualTo("booking.quote.response");
        JsonNode quote = answer.envelope().at("/payload/data");
        assertThat(quote.path("quoteRequestId").asText()).isEqualTo("qr-premium");
        assertThat(quote.path("membership").asText()).isEqualTo("PREMIUM");
        assertThat(quote.path("discountPackageId").asText()).isEqualTo(PACKAGE.toString());
        assertThat(quote.at("/subtotalAmount/amount").asLong()).isEqualTo(13334);
        assertThat(quote.at("/discountAmount/amount").asLong()).isEqualTo(1334);
        assertThat(quote.at("/totalAmount/amount").asLong()).isEqualTo(12000);
        assertThat(quote.path("inventoryHoldStatus").asText()).isEqualTo("HELD");
        assertOneHoldOfTwoNights();
    }

    @Test
    void aRoomWithNoPackageIsQuotedAtFullPrice() {
        send("qr-no-package", 1, "c-premium", room.toString());

        JsonNode quote = answer("qr-no-package", 1).envelope().at("/payload/data");

        assertThat(quote.path("membership").asText()).isEqualTo("PREMIUM");
        assertThat(quote.path("discountPackageId").isNull()).isTrue();
        assertThat(quote.at("/discountAmount/amount").asLong(-1)).isZero();
        assertThat(quote.at("/totalAmount/amount").asLong()).isEqualTo(13334);
    }

    @Test
    void whileCpIsSilentTenQuotesAndAnotherRequestAreAllAnsweredInTime() {
        long[] sentAt = new long[10];
        for (int i = 0; i < 10; i++) {
            sentAt[i] = send("qr-silent-" + i, 1, "c-silent-" + i, room.toString());
        }
        long otherSentAt = send("qr-other", 1, "c-standard", UUID.randomUUID().toString()); // no such room: CP is not asked

        Answer other = answer("qr-other", 1);
        assertThat(other.error()).isEqualTo("ROOM_NOT_FOUND");
        assertThat(time(otherSentAt, other)).isLessThan(CP_LIMIT);
        for (int i = 0; i < 10; i++) {
            Answer quote = answer("qr-silent-" + i, 1);
            assertThat(quote.error()).isEqualTo("TEMPORARILY_UNAVAILABLE");
            assertThat(quote.envelope().at("/payload/error/retryable").asBoolean()).isTrue();
            assertThat(time(sentAt[i], quote)).isLessThan(CP_LIMIT);
            assertThat(other.arrivedAt()).as("the other request does not wait for a quote").isLessThan(quote.arrivedAt());
        }
        assertThat(count("booking_quote")).isZero();
        assertThat(count("room_inventory_day")).isZero();
    }

    @Test
    void aBurstIsQuotedWhenCpAnswers() {
        for (int i = 0; i < 40; i++) {
            send("qr-burst-" + i, 1, "c-standard-" + i, room.toString());
        }
        for (int i = 0; i < 40; i++) {
            assertThat(answer("qr-burst-" + i, 1).error()).isEmpty();
        }
        assertThat(count("booking_quote")).isEqualTo(40);
    }

    @Test
    void aStuckShardIsReportedInTimeAndTheOtherShardGoesOn() throws Exception {
        UUID onShard2 = UUID.randomUUID();
        addRoom(onShard2);
        assertThat(DATABASES_UNDER_TEST.shard(SHARD_2).queryForObject("SELECT count(*) FROM room_snapshot", Integer.class)).isOne();
        long[] sentAt = new long[16];
        try (var stuck = shard.getDataSource().getConnection()) {
            stuck.setAutoCommit(false);
            stuck.createStatement().execute("LOCK TABLE room_snapshot IN ACCESS EXCLUSIVE MODE");
            for (int i = 0; i < 16; i++) {
                sentAt[i] = send("qr-stuck-" + i, 1, "c-standard-" + i, room.toString());
            }
            long healthySentAt = send("qr-healthy", 1, "c-standard", onShard2.toString());

            Answer healthy = answer("qr-healthy", 1);
            assertThat(healthy.error()).isEmpty();
            assertThat(time(healthySentAt, healthy)).isLessThan(Duration.ofSeconds(1));
            for (int i = 0; i < 16; i++) {
                Answer quote = answer("qr-stuck-" + i, 1);
                assertThat(quote.error()).isEqualTo("TEMPORARILY_UNAVAILABLE");
                assertThat(time(sentAt[i], quote)).isLessThan(CP_LIMIT);
            }
            stuck.rollback();
        }
    }

    /** PP-05 as CP sends it: keyed by the booking, the same payload on the resend. */
    @Test
    void aCustomerCancelsTheirPaidBookingAndEveryAttemptGetsTheSameAnswer() {
        JsonNode quote = quote("qr-cancel", "c-standard", room);
        pay(quote, "o-cancel", 1, "c-standard");
        String id = decision("o-cancel", 1).envelope().at("/payload/data/bookingId").asText();

        for (int attempt = 1; attempt <= 2; attempt++) {
            producer.send(new ProducerRecord<>("rs.pp.booking.request", id, """
                    {"messageId": "%s", "correlationId": "cancel-1", "type": "booking.cancel.request",
                     "timestamp": "2026-12-27T02:00:00Z", "attempt": %d, "payload": {"cancellationId": "c-1",
                     "platformId": "platform-14", "bookingId": "%s", "customerId": "c-standard", "reason": null}}
                    """.formatted(UUID.randomUUID(), attempt, id)));
        }
        producer.flush();

        Answer first = answerTo("cancel-1", 1, Duration.ofSeconds(10));
        assertThat(first.topic()).isEqualTo("rs.pp.booking.response");
        assertThat(first.key()).isEqualTo(id);
        assertThat(first.envelope().path("type").asText()).isEqualTo("booking.cancel.response");
        assertThat(first.envelope().at("/payload/data/bookingStatus").asText()).isEqualTo("CANCELLED_BY_CUSTOMER");
        assertThat(first.envelope().at("/payload/data/payment/returnPayoutStatus").asText()).isEqualTo("PENDING");
        assertThat(answerTo("cancel-1", 2, Duration.ofSeconds(10)).envelope().path("payload"))
                .isEqualTo(first.envelope().path("payload"));
        pay(quote, "o-cancel", 2, "c-standard"); // a late PP-04 resend must not book it again
        assertThat(decision("o-cancel", 2).envelope().at("/payload/data/bookingStatus").asText())
                .isEqualTo("CANCELLED_BY_CUSTOMER");
        assertThat(shard.queryForList("SELECT reserved_quantity FROM room_inventory_day", Integer.class)).containsExactly(0, 0);
    }

    @Test
    void aPaidQuoteBecomesOneBookingAndEveryAttemptGetsTheSameAnswer() {
        JsonNode quote = quote("qr-paid", "c-standard", room);

        pay(quote, "o-paid", 1, "c-standard");
        pay(quote, "o-paid", 2, "c-standard");
        Answer first = decision("o-paid", 1);

        assertThat(first.topic()).isEqualTo("rs.pp.booking.response");
        assertThat(first.key()).isEqualTo("o-paid");
        assertThat(first.envelope().path("type").asText()).isEqualTo("booking.create.response");
        JsonNode data = first.envelope().at("/payload/data");
        assertThat(data.path("orderDecision").asText()).isEqualTo("ACCEPTED");
        assertThat(data.path("bookingStatus").asText()).isEqualTo("PENDING");
        assertThat(data.path("propertyTimeZone").asText()).isEqualTo("America/New_York");
        assertThat(data.at("/payment/captureReference").asText()).isEqualTo("capture-o-paid");
        assertThat(decision("o-paid", 2).envelope().path("payload")).isEqualTo(first.envelope().path("payload"));
        assertThat(count("booking")).isOne();
        assertThat(shard.queryForList("SELECT held_quantity FROM room_inventory_day", Integer.class)).containsExactly(0, 0);
        assertThat(shard.queryForList("SELECT reserved_quantity FROM room_inventory_day", Integer.class)).containsExactly(1, 1);
    }

    @Test
    void aLatePaymentIsRejectedAsADecision() {
        JsonNode quote = quote("qr-late", "c-standard", room);
        shard.update("UPDATE booking_quote SET expires_at = now() - interval '1 second'");

        pay(quote, "o-late", 1, "c-standard");

        JsonNode payload = decision("o-late", 1).envelope().path("payload");
        assertThat(payload.has("error")).isFalse();
        assertThat(payload.at("/data/orderDecision").asText()).isEqualTo("REJECTED");
        assertThat(payload.at("/data/error/code").asText()).isEqualTo("QUOTE_EXPIRED");
        assertThat(count("booking")).isZero();
    }

    /** PP-06b, as CP sends it after it lost the PP-04 reply. */
    private static JsonNode lookUp(String orderId, String customer) {
        String id = "lookup-" + UUID.randomUUID();
        producer.send(new ProducerRecord<>("rs.pp.booking.request", orderId, """
                {"messageId": "%s", "correlationId": "%s", "type": "booking.lookup.request",
                 "timestamp": "2026-12-22T02:04:00Z", "attempt": 1, "payload": {
                 "platformId": "platform-14", "customerId": "%s", "orderId": "%s"}}
                """.formatted(UUID.randomUUID(), id, customer, orderId)));
        producer.flush();
        Answer answer = answerTo(id, 1, Duration.ofSeconds(10));
        assertThat(answer.topic()).isEqualTo("rs.pp.booking.response");
        assertThat(answer.key()).isEqualTo(orderId);
        assertThat(answer.envelope().path("type").asText()).isEqualTo("booking.lookup.response");
        return answer.envelope().at("/payload/data");
    }

    @Test
    void aLostReplyIsRecoveredWithoutASecondBooking() {
        JsonNode quote = quote("qr-lost", "c-standard", room);
        assertThat(lookUp("o-lost", "c-standard").path("orderDecision").asText()).isEqualTo("UNKNOWN");
        pay(quote, "o-lost", 1, "c-standard");
        JsonNode reply = decision("o-lost", 1).envelope().at("/payload/data"); // CP never saw this one

        JsonNode found = lookUp("o-lost", "c-standard");

        assertThat(found.path("orderDecision").asText()).isEqualTo("ACCEPTED");
        assertThat(found.path("bookingId")).isEqualTo(reply.path("bookingId"));
        assertThat(found.at("/booking/payment")).isEqualTo(reply.path("payment"));
        assertThat(lookUp("o-lost", "c-other").path("orderDecision").asText()).isEqualTo("UNKNOWN");
        assertThat(count("booking")).isOne();
        assertThat(shard.queryForList("SELECT reserved_quantity FROM room_inventory_day", Integer.class)).containsExactly(1, 1);
    }

    /** PP-06a, as CP sends it. {@code page} holds the optional fields, for example {@code , "limit": 1}. */
    private static JsonNode listBookings(String customer, String page) {
        String id = "list-" + UUID.randomUUID();
        producer.send(new ProducerRecord<>("rs.pp.booking.request", customer, """
                {"messageId": "%s", "correlationId": "%s", "type": "booking.list.request",
                 "timestamp": "2026-12-22T02:05:00Z", "attempt": 1, "payload": {
                 "platformId": "platform-14", "customerId": "%s"%s}}
                """.formatted(UUID.randomUUID(), id, customer, page)));
        producer.flush();
        Answer answer = answerTo(id, 1, Duration.ofSeconds(10));
        assertThat(answer.topic()).isEqualTo("rs.pp.booking.response");
        assertThat(answer.key()).isEqualTo(customer);
        assertThat(answer.envelope().path("type").asText()).isEqualTo("booking.list.response");
        return answer.envelope().at("/payload/data");
    }

    @Test
    void aCustomerListsTheirBookingsFromBothShards() {
        UUID roomOnShard2 = UUID.randomUUID();
        addRoom(roomOnShard2); // the second branch goes to shard 2
        pay(quote("qr-list-1", "c-standard", room), "o-list-1", 1, "c-standard");
        pay(quote("qr-list-2", "c-standard", roomOnShard2), "o-list-2", 1, "c-standard");
        List<String> booked = Stream.of("o-list-1", "o-list-2")
                .map(order -> decision(order, 1).envelope().at("/payload/data/bookingId").asText()).toList();
        assertThat(count("booking")).isOne(); // of the two, on shard 1

        JsonNode first = listBookings("c-standard", ", \"limit\": 1");
        JsonNode last = listBookings("c-standard", ", \"limit\": 1, \"cursor\": " + first.path("nextCursor"));

        assertThat(first.path("items")).hasSize(1);
        assertThat(last.path("items")).hasSize(1);
        assertThat(last.path("nextCursor").isNull()).isTrue();
        assertThat(List.of(first.at("/items/0/bookingId").asText(), last.at("/items/0/bookingId").asText()))
                .containsExactlyInAnyOrderElementsOf(booked);
        assertThat(listBookings("c-other", "").path("items")).isEmpty();
    }

    @Test
    void aPaidOrderAndAReleaseDoNotWaitForQuotesEvenWhenEveryQuoteThreadIsBusy() {
        JsonNode quote = quote("qr-first", "c-standard", room);
        JsonNode abandoned = quote("qr-second", "c-standard-2", room);
        int more = QuoteConfiguration.MAX_RUNNING_QUOTES + 6;
        for (int i = 0; i < more; i++) {
            send("qr-full-" + i, 1, "c-silent-" + i, room.toString());
        }

        long sentAt = pay(quote, "o-busy", 1, "c-standard");
        String release = release(abandoned, "c-standard-2");

        Answer order = decision("o-busy", 1);
        assertThat(order.envelope().at("/payload/data/orderDecision").asText()).isEqualTo("ACCEPTED");
        assertThat(time(sentAt, order)).isLessThan(Duration.ofSeconds(1));
        assertThat(releasedState(release)).isEqualTo("RELEASED");
        long refused = 0;
        for (int i = 0; i < more; i++) {
            refused += answer("qr-full-" + i, 1).envelope().at("/payload/error/message").asText().startsWith("Too busy") ? 1 : 0;
        }
        assertThat(refused).as("the quote threads were all busy").isPositive();
    }

    @Test
    void aStuckShardDoesNotRejectAPaidOrderOrHoldUpTheOtherShard() throws Exception {
        UUID onShard2 = UUID.randomUUID();
        addRoom(onShard2);
        JsonNode stuckQuote = quote("qr-stuck-paid", "c-standard", room);
        JsonNode healthyQuote = quote("qr-healthy-paid", "c-standard", onShard2);
        try (var stuck = shard.getDataSource().getConnection()) {
            stuck.setAutoCommit(false);
            stuck.createStatement().execute("LOCK TABLE order_decision IN ACCESS EXCLUSIVE MODE");
            long stuckSentAt = pay(stuckQuote, "o-stuck", 1, "c-standard");
            long healthySentAt = pay(healthyQuote, "o-healthy", 1, "c-standard");

            Answer healthy = decision("o-healthy", 1);
            assertThat(healthy.envelope().at("/payload/data/orderDecision").asText()).isEqualTo("ACCEPTED");
            assertThat(time(healthySentAt, healthy)).isLessThan(Duration.ofSeconds(1));
            Answer late = decision("o-stuck", 1);
            assertThat(late.error()).isEqualTo("TEMPORARILY_UNAVAILABLE");
            assertThat(time(stuckSentAt, late)).isLessThan(CP_LIMIT);
            stuck.rollback();
        }
        pay(stuckQuote, "o-stuck", 2, "c-standard");
        assertThat(decision("o-stuck", 2).envelope().at("/payload/data/orderDecision").asText()).isEqualTo("ACCEPTED");
    }

    @Test
    void aBurstOfPaidOrdersIsAccepted() {
        var quotes = new ArrayList<JsonNode>();
        for (int i = 0; i < 40; i++) {
            quotes.add(quote("qr-many-" + i, "c-standard-" + i, room));
        }
        for (int i = 0; i < 40; i++) {
            pay(quotes.get(i), "o-many-" + i, 1, "c-standard-" + i);
        }
        for (int i = 0; i < 40; i++) {
            assertThat(decision("o-many-" + i, 1).envelope().at("/payload/data/orderDecision").asText()).isEqualTo("ACCEPTED");
        }
        assertThat(count("booking")).isEqualTo(40);
        assertThat(shard.queryForList("SELECT reserved_quantity FROM room_inventory_day", Integer.class)).containsExactly(40, 40);
    }

    /** PP-10, field for field as CP's HoldReleaseService sends it: without a platformId and with the quote as key. */
    private static String release(JsonNode quote, String customer) {
        String id = "release-" + UUID.randomUUID();
        producer.send(new ProducerRecord<>("rs.pp.booking.request", quote.path("quoteId").asText(), """
                {"messageId": "%s", "correlationId": "%s", "type": "booking.quote.release.request",
                 "timestamp": "2026-12-22T02:04:00Z", "attempt": 1, "payload": {
                 "quoteId": %s, "quoteRequestId": %s, "customerId": "%s", "reasonCode": "CUSTOMER_ABANDONED",
                 "idempotencyKey": "cp-release-%s"}}
                """.formatted(UUID.randomUUID(), id, quote.path("quoteId"), quote.path("quoteRequestId"), customer,
                quote.path("quoteRequestId").asText())));
        producer.flush();
        return id;
    }

    private static String releasedState(String releaseId) {
        return answerTo(releaseId, 1, Duration.ofSeconds(10)).envelope().at("/payload/data/holdStatus").asText();
    }

    @Test
    void anAbandonedQuoteFreesItsRoomsAndALaterPaymentIsRejected() {
        JsonNode quote = quote("qr-abandoned", "c-standard", room);

        Answer answer = answerTo(release(quote, "c-standard"), 1, Duration.ofSeconds(10));

        assertThat(answer.topic()).isEqualTo("rs.pp.booking.response");
        assertThat(answer.key()).isEqualTo(quote.path("quoteId").asText());
        assertThat(answer.envelope().path("type").asText()).isEqualTo("booking.quote.release.response");
        assertThat(answer.envelope().at("/payload/data/holdStatus").asText()).isEqualTo("RELEASED");
        assertThat(shard.queryForList("SELECT held_quantity FROM room_inventory_day", Integer.class)).containsExactly(0, 0);
        pay(quote, "o-abandoned", 1, "c-standard");
        assertThat(decision("o-abandoned", 1).envelope().at("/payload/data/error/code").asText()).isEqualTo("QUOTE_EXPIRED");
        assertThat(count("booking")).isZero();
    }

    @Test
    void aPaymentAndAReleaseAtTheSameTimeNeverLoseOrDoubleARoom() {
        int pairs = 20;
        var quotes = new ArrayList<JsonNode>();
        for (int i = 0; i < pairs; i++) {
            quotes.add(quote("qr-race-" + i, "c-standard-" + i, room));
        }
        var releases = new ArrayList<String>();
        for (int i = 0; i < pairs; i++) {
            if (i % 2 == 0) {
                pay(quotes.get(i), "o-race-" + i, 1, "c-standard-" + i);
                releases.add(release(quotes.get(i), "c-standard-" + i));
            } else {
                releases.add(release(quotes.get(i), "c-standard-" + i));
                pay(quotes.get(i), "o-race-" + i, 1, "c-standard-" + i);
            }
        }
        int accepted = 0;
        for (int i = 0; i < pairs; i++) {
            boolean paid = decision("o-race-" + i, 1).envelope().at("/payload/data/orderDecision").asText().equals("ACCEPTED");
            assertThat(releasedState(releases.get(i))).isEqualTo(paid ? "CONVERTED" : "RELEASED");
            accepted += paid ? 1 : 0;
        }
        assertThat(count("booking")).isEqualTo(accepted);
        assertThat(shard.queryForList("SELECT held_quantity FROM room_inventory_day", Integer.class)).containsExactly(0, 0);
        assertThat(shard.queryForList("SELECT reserved_quantity FROM room_inventory_day", Integer.class))
                .containsExactly(accepted, accepted);
    }

    @Test
    void aResendDuringTheFirstAttemptMakesOneHoldAndGetsTheSameQuote() {
        send("qr-resend", 1, "c-slow-resend", room.toString());
        send("qr-resend", 2, "c-slow-resend", room.toString());

        Answer first = answer("qr-resend", 1);
        Answer second = answer("qr-resend", 2);

        // Both asked CP, so the second attempt began before the first had stored its quote.
        assertThat(MEMBERSHIP_REQUESTS.stream().filter("c-slow-resend"::equals)).hasSize(2);
        assertThat(first.envelope().at("/payload/data/quoteId").asText()).isNotEmpty();
        assertThat(second.envelope().path("payload")).isEqualTo(first.envelope().path("payload"));
        assertOneHoldOfTwoNights();
    }

    @Test
    void aQuoteRunningWhenTheServiceStopsIsAnsweredAndTheResendLeavesOneHold() {
        send("qr-stop", 1, "c-slow-stop", room.toString());
        Awaitility.await().atMost(Duration.ofSeconds(5)).pollInterval(10, MILLISECONDS)
                .until(() -> MEMBERSHIP_REQUESTS.contains("c-slow-stop"));

        booking.close();
        try {
            // The quote, or TEMPORARILY_UNAVAILABLE when the reply listener stopped before CP answered.
            Answer first = answer("qr-stop", 1);
            assertThat(first.envelope().at("/payload/data").isObject()
                    || first.error().equals("TEMPORARILY_UNAVAILABLE")).as("%s", first).isTrue();
        } finally {
            booking = startBooking();
        }
        send("qr-stop", 2, "c-slow-stop", room.toString());
        assertThat(answer("qr-stop", 2).envelope().at("/payload/data/quoteId").asText()).isNotEmpty();
        assertOneHoldOfTwoNights();
    }
}
