package com.roomscanner.pp.booking.order;

import static com.roomscanner.pp.booking.order.OrderFixture.CODEC;
import static com.roomscanner.pp.booking.order.OrderFixture.payload;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.roomscanner.pp.booking.BookingDatabasesTestSupport;
import com.roomscanner.pp.booking.BookingServiceApplication;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.kafka.KafkaContainer;

/**
 * PP-BOOK-U01 (#281): two copies of the service share the requests, and one takes over when the other is killed. The
 * copies are processes of their own, because a context that is closed says goodbye to Kafka and a crash does not. Their
 * logs are in {@code target/two-copies}.
 */
class TwoCopiesTest extends BookingDatabasesTestSupport {

    private static final Logger log = LoggerFactory.getLogger(TwoCopiesTest.class);

    private static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.1.1");
    private static final String REQUESTS = "rs.pp.booking.request";
    private static final String REPLIES = "rs.pp.booking.response";
    private static final int PARTITIONS = 3;
    private static final LocalDate ARRIVAL = LocalDate.now().plusDays(30);

    /** What CP does (D1): four attempts, five seconds each. After that it does not know if the order was booked. */
    private static final int CP_ATTEMPTS = 4;
    private static final Duration CP_WAIT = Duration.ofSeconds(5);

    private static Admin admin;
    private static KafkaProducer<String, String> producer;
    private static KafkaConsumer<String, String> consumer;
    private static final Map<String, Process> COPIES = new ConcurrentHashMap<>();

    private final JdbcTemplate shard = DATABASES_UNDER_TEST.shard(SHARD_2);
    private final Map<String, JsonNode> replies = new HashMap<>();
    private final UUID room = UUID.randomUUID();
    private final UUID branch = UUID.randomUUID();
    private final UUID provider = UUID.randomUUID();

    @BeforeAll
    static void start() throws Exception {
        KAFKA.start();
        admin = Admin.create(Map.of("bootstrap.servers", KAFKA.getBootstrapServers()));
        admin.createTopics(List.of(REQUESTS, REPLIES, "rs.pp.booking.outcome", "rs.cp.customer.response",
                "pp.discount.response", "pp.room.events").stream()
                .map(name -> new NewTopic(name, PARTITIONS, (short) 1)).toList()).all().get();
        producer = new KafkaProducer<>(Map.of("bootstrap.servers", KAFKA.getBootstrapServers()),
                new StringSerializer(), new StringSerializer());
        consumer = new KafkaConsumer<>(Map.of("bootstrap.servers", KAFKA.getBootstrapServers(),
                "auto.offset.reset", "earliest"), new StringDeserializer(), new StringDeserializer());
        consumer.assign(IntStream.range(0, PARTITIONS).mapToObj(n -> new TopicPartition(REPLIES, n)).toList());
        Runtime.getRuntime().addShutdownHook(new Thread(TwoCopiesTest::killAll)); // also when the test run is cut off
        startCopy("copy-b");
    }

    @AfterAll
    static void stop() {
        killAll();
        consumer.close();
        producer.close();
        admin.close();
        KAFKA.stop();
    }

    @BeforeEach
    void seedARoom() {
        emptyAllTables();
        DATABASES_UNDER_TEST.directory().update("INSERT INTO branch_shard_map (branch_id, shard_id) VALUES (?, 2)", branch);
        shard.update("""
                INSERT INTO room_snapshot (room_id, provider_id, branch_id, name, status, bookable, quantity, capacity,
                    price_amount, currency, timezone, source_version)
                VALUES (?, ?, ?, 'Double', 'ACTIVE', true, 9, 2, 6667, 'USD', 'Asia/Ho_Chi_Minh', 1)
                """, room, provider, branch);
        for (int night = 0; night < 2; night++) {
            shard.update("INSERT INTO room_inventory_day (room_id, stay_date, branch_id, total_quantity) VALUES (?, ?, ?, 9)",
                    room, ARRIVAL.plusDays(night), branch);
        }
    }

    @AfterEach
    void killTheFirstCopy() {
        kill("copy-a");
        awaitPartitions(Map.of("copy-b", PARTITIONS));
    }

    @Test
    void bothCopiesAnswerAndAKilledOneComesBackByItself() throws Exception {
        startCopy("copy-a");
        awaitBothCopies();
        payOnEveryPartition();

        long killed = System.nanoTime();
        kill("copy-a");
        awaitPartitions(Map.of("copy-b", PARTITIONS));
        log.info("Kafka gave the partitions of a killed copy to the other one after {} ms", millisSince(killed));
        payOnEveryPartition();

        startCopy("copy-a");
        awaitBothCopies();
        payOnEveryPartition();
        assertThat(count("booking")).isEqualTo(3 * PARTITIONS);
    }

    @Test
    void anOrderThatWasNotWrittenYetWhenItsCopyDiedIsBookedOnce() throws Exception {
        startCopy("copy-a");
        awaitBothCopies();
        ObjectNode order = order();

        var transaction = new TransactionTemplate(new DataSourceTransactionManager(shard.getDataSource()));
        payLikeCp(order, () -> transaction.executeWithoutResult(status -> {
            shard.queryForList("SELECT 1 FROM booking_quote FOR UPDATE");
            send(order, 1, partitionOf("copy-a"));
            // Asked over another connection: inside a transaction PostgreSQL keeps showing the first answer.
            awaitThat(() -> DATABASES_UNDER_TEST.directory().queryForObject("""
                    SELECT count(*) FROM pg_stat_activity WHERE datname = 'booking_shard_2' AND wait_event_type = 'Lock'
                    """, Integer.class) == 1); // the copy is in the middle of the order
            kill("copy-a");
        }));

        assertBookedOnce();
    }

    @Test
    void anOrderThatWasWrittenButNotAnsweredWhenItsCopyDiedIsBookedOnce() throws Exception {
        startCopy("copy-a", "--spring.kafka.producer.properties.linger.ms=60000"); // its answers wait in its memory
        awaitBothCopies();
        ObjectNode order = order();

        payLikeCp(order, () -> {
            send(order, 1, partitionOf("copy-a"));
            awaitThat(() -> count("booking") == 1);
            kill("copy-a");
        });

        assertThat(replies).doesNotContainKey(order.get("orderId").asText() + "/1");
        assertBookedOnce();
    }

    // ---- CP

    /** The first attempt goes to the copy that dies. CP sends the next ones until it has an answer. */
    private void payLikeCp(ObjectNode order, Runnable firstAttempt) {
        int partition = partitionOf("copy-a");
        long started = System.nanoTime();
        firstAttempt.run();
        String id = order.get("orderId").asText();
        for (int attempt = 1; attempt <= CP_ATTEMPTS; attempt++) {
            if (attempt > 1) send(order, attempt, partition);
            long waitUntil = started + CP_WAIT.multipliedBy(attempt).toNanos();
            while (System.nanoTime() < waitUntil) {
                readReplies();
                JsonNode answer = replies.entrySet().stream().filter(e -> e.getKey().startsWith(id + "/"))
                        .map(Map.Entry::getValue).findFirst().orElse(null);
                if (answer != null) {
                    log.info("CP got its answer after {} ms", millisSince(started));
                    assertThat(answer.at("/data/orderDecision").asText()).isEqualTo("ACCEPTED");
                    return;
                }
            }
        }
        throw new AssertionError("CP gave up: no answer to " + CP_ATTEMPTS + " attempts");
    }

    private void payOnEveryPartition() {
        for (int partition = 0; partition < PARTITIONS; partition++) {
            ObjectNode order = order();
            send(order, 1, partition);
            awaitThat(() -> {
                readReplies();
                return replies.containsKey(order.get("orderId").asText() + "/1");
            });
        }
    }

    private static void send(ObjectNode order, int attempt, int partition) {
        String id = order.get("orderId").asText();
        String request = """
                {"messageId": "%s", "correlationId": "%s", "type": "booking.create.request",
                 "timestamp": "2026-12-31T12:00:00Z", "attempt": %d, "payload": %s}
                """.formatted(UUID.randomUUID(), id, attempt, order);
        producer.send(new ProducerRecord<>(REQUESTS, partition, id, request));
        producer.flush();
    }

    private void readReplies() {
        for (var record : consumer.poll(Duration.ofMillis(50))) {
            var reply = CODEC.decode(record.value());
            replies.put(reply.correlationId() + "/" + reply.attempt(), reply.payload());
        }
    }

    // ---- PP

    /** An order for a new quote, one room for two nights. */
    private ObjectNode order() {
        UUID quote = UUID.randomUUID();
        DATABASES_UNDER_TEST.directory().update("""
                INSERT INTO booking_locator (ref_type, ref_value, branch_id, shard_id) VALUES ('QUOTE', ?, ?, 2)
                """, quote, branch);
        shard.update("""
                INSERT INTO booking_quote (quote_id, platform_code, quote_request_id, request_hash, customer_id,
                    provider_id, branch_id, room_id, check_in, check_out, quantity, adults, children, membership,
                    subtotal_amount, discount_amount, total_amount, currency, hold_status, expires_at)
                VALUES (?, 'platform-14', ?, repeat('a', 64), 'c-9', ?, ?, ?, ?, ?, 1, 2, 0, 'PREMIUM',
                    13334, 1334, 12000, 'USD', 'HELD', now() + interval '10 minutes')
                """, quote, "qr-" + quote, provider, branch, room, ARRIVAL, ARRIVAL.plusDays(2));
        for (int night = 0; night < 2; night++) {
            shard.update("INSERT INTO quote_hold_night (quote_id, stay_date, room_id, quantity) VALUES (?, ?, ?, 1)",
                    quote, ARRIVAL.plusDays(night), room);
        }
        shard.update("UPDATE room_inventory_day SET held_quantity = held_quantity + 1");
        return payload().put("quoteId", quote.toString()).put("quoteRequestId", "qr-" + quote)
                .put("orderId", "o-" + quote).put("merchantReference", "o-" + quote)
                .put("idempotencyKey", "booking-o-" + quote).put("cpPaymentId", "pay-" + quote)
                .put("captureReference", "capture-" + quote).put("roomId", room.toString())
                .put("branchId", branch.toString()).put("providerId", provider.toString())
                .put("checkIn", ARRIVAL.toString()).put("checkOut", ARRIVAL.plusDays(2).toString());
    }

    private void assertBookedOnce() {
        assertThat(count("booking")).isOne();
        assertThat(count("payment")).isOne();
        assertThat(shard.queryForList("SELECT DISTINCT held_quantity || '/' || reserved_quantity FROM room_inventory_day",
                String.class)).containsExactly("0/1");
    }

    private int count(String table) {
        return shard.queryForObject("SELECT count(*) FROM " + table, Integer.class);
    }

    // ---- The copies

    private static void startCopy(String name, String... settings) throws IOException {
        var command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"), BookingServiceApplication.class.getName(),
                "--spring.kafka.client-id=" + name));
        command.addAll(serviceArguments(KAFKA.getBootstrapServers(), settings));
        File output = new File("target/two-copies/" + name + ".log");
        output.getParentFile().mkdirs();
        COPIES.put(name, new ProcessBuilder(command).redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.appendTo(output)).start());
    }

    /** SIGKILL: the copy cannot finish anything or leave its Kafka group. */
    private static void kill(String name) {
        Process copy = COPIES.remove(name);
        if (copy != null) copy.destroyForcibly().onExit().join();
    }

    private static void killAll() {
        COPIES.values().forEach(Process::destroyForcibly);
    }

    private static void awaitBothCopies() {
        Awaitility.await().atMost(Duration.ofSeconds(90)).pollInterval(200, MILLISECONDS)
                .until(() -> partitions().keySet(), owners -> owners.size() == 2);
    }

    private static void awaitPartitions(Map<String, Integer> expected) {
        Awaitility.await().atMost(Duration.ofSeconds(90)).pollInterval(200, MILLISECONDS).until(() ->
                partitions().entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey, e -> e.getValue().size())),
                expected::equals);
    }

    private static int partitionOf(String copy) {
        return partitions().get(copy).getFirst();
    }

    /** Which copy reads which partitions of the request topic. */
    private static Map<String, List<Integer>> partitions() {
        try {
            var owners = new HashMap<String, List<Integer>>();
            for (var member : admin.describeConsumerGroups(List.of("rs.pp.booking")).all().get().get("rs.pp.booking").members()) {
                List<Integer> owned = member.assignment().topicPartitions().stream()
                        .filter(partition -> partition.topic().equals(REQUESTS)).map(TopicPartition::partition).toList();
                if (!owned.isEmpty()) owners.put(member.clientId().substring(0, "copy-a".length()), owned);
            }
            return owners;
        } catch (ExecutionException noGroupYet) {
            return Map.of();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static void awaitThat(Callable<Boolean> condition) {
        Awaitility.await().atMost(Duration.ofSeconds(10)).pollInterval(20, MILLISECONDS).until(condition);
    }

    private static long millisSince(long nanoTime) {
        return Duration.ofNanos(System.nanoTime() - nanoTime).toMillis();
    }
}
