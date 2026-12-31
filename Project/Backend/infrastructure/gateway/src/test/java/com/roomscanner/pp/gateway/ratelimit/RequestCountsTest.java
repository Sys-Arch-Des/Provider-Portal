package com.roomscanner.pp.gateway.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import com.roomscanner.pp.gateway.login.MutableClock;
import com.roomscanner.pp.gateway.ratelimit.RequestCounts.Count;
import io.lettuce.core.KillArgs;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisURI;
import io.lettuce.core.api.StatefulRedisConnection;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/** M2-68: a Redis that refuses, that hangs, and that comes back. The clock moves only when a test moves it. */
@Testcontainers
class RequestCountsTest {

    private static final String PASSWORD = "rate-test";
    private static final Duration TIMEOUT = Duration.ofMillis(500);
    private static final Duration WINDOW = Duration.ofSeconds(60);

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379)
            .withCommand("redis-server", "--requirepass", PASSWORD);

    private final MutableClock clock = new MutableClock();
    private final List<RequestCounts> opened = new ArrayList<>();
    private final String key = "pp:rate:test:" + UUID.randomUUID();

    @AfterEach
    void close() {
        opened.forEach(RequestCounts::destroy);
    }

    @Test
    void requestsAreCountedAndReadWithTheTimeLeft() {
        var counts = counts(REDIS.getMappedPort(6379), PASSWORD);

        assertThat(await(counts.read(key))).isEqualTo(Count.NONE);
        assertThat(await(counts.add(key)).requests()).isEqualTo(1);
        assertThat(await(counts.add(key)).requests()).isEqualTo(2);
        Count read = await(counts.read(key));
        assertThat(read.requests()).isEqualTo(2);
        assertThat(read.left()).isBetween(Duration.ofSeconds(1), WINDOW);
    }

    @Test
    void aRedisThatRefusesTheConnectionLimitsNobody() {
        assertThat(await(counts(1, PASSWORD).add(key))).isEqualTo(Count.NONE);
    }

    @Test
    void aWrongPasswordLimitsNobody() {
        assertThat(await(counts(REDIS.getMappedPort(6379), "wrong").add(key))).isEqualTo(Count.NONE);
    }

    /** Hangs in the middle of the work, as a frozen machine does: it still accepts connections and never answers. */
    @Test
    void aRedisThatHangsDelaysOnlyAFewRequestsAndIsUsedAgainWhenItIsBack() {
        var counts = counts(REDIS.getMappedPort(6379), PASSWORD);
        assertThat(await(counts.add(key)).requests()).isEqualTo(1);

        paused(() -> {
            for (int i = 0; i < RequestCounts.FAILURES; i++) assertThat(await(counts.add(key))).isEqualTo(Count.NONE);
            assertThat(timeOf(() -> addAtOnce(counts, 500))).isLessThan(TIMEOUT);

            clock.advance(RequestCounts.RETRY_AFTER); // one request tries again and the others do not wait for it
            assertThat(await(counts.add(key))).isEqualTo(Count.NONE);
            assertThat(timeOf(() -> addAtOnce(counts, 500))).isLessThan(TIMEOUT);
        });

        assertCountedAgain(counts);
        long before = await(counts.add(key)).requests();
        assertThat(await(counts.add(key)).requests()).isEqualTo(before + 1);
    }

    @Test
    void requestsThatFindASilentRedisTogetherWaitOnceAndNotOneAfterTheOther() {
        var counts = counts(REDIS.getMappedPort(6379), PASSWORD); // not connected yet

        paused(() -> assertThat(timeOf(() -> addAtOnce(counts, 500))).isLessThan(TIMEOUT.multipliedBy(3)));

        assertCountedAgain(counts);
    }

    @Test
    void aLostConnectionIsOpenedAgainAndOneIsEnoughForAllRequests() {
        var counts = counts(REDIS.getMappedPort(6379), PASSWORD);
        addAtOnce(counts, 200);
        try (RedisClient client = adminClient(); StatefulRedisConnection<String, String> admin = client.connect()) {
            assertThat(admin.sync().clientKill(KillArgs.Builder.typeNormal().skipme())).isEqualTo(1);

            // The gateway may see the loss only after a request or two, which are then not counted.
            assertCountedAgain(counts);
            assertThat(await(counts.add(key)).requests()).isGreaterThan(201);
            assertThat(gatewayConnections(admin)).hasSize(1);
        }
    }

    /** After a network cut the old connection can look open for many minutes, and nothing on it is ever answered. */
    @Test
    void aConnectionThatStoppedAnsweringIsReplaced() {
        var counts = counts(REDIS.getMappedPort(6379), PASSWORD);
        try (RedisClient client = adminClient(); StatefulRedisConnection<String, String> admin = client.connect()) {
            await(counts.add(key));
            List<String> before = gatewayConnections(admin);
            assertThat(before).hasSize(1);

            paused(() -> addAtOnce(counts, RequestCounts.FAILURES));
            assertCountedAgain(counts);

            assertThat(gatewayConnections(admin)).hasSize(1).doesNotContainAnyElementsOf(before);
        }
    }

    private static RedisClient adminClient() {
        return RedisClient.create(RedisURI.builder().withHost(REDIS.getHost()).withPort(REDIS.getMappedPort(6379))
                .withPassword(PASSWORD.toCharArray()).build());
    }

    /** The ids of all connections but this one. */
    private static List<String> gatewayConnections(StatefulRedisConnection<String, String> admin) {
        String own = "id=" + admin.sync().clientId();
        return admin.sync().clientList().lines().map(line -> line.split(" ")[0]).filter(id -> !id.equals(own)).toList();
    }

    /** The clock jumps, so the first new requests can still meet the connection or the attempt that is about to fail. */
    private void assertCountedAgain(RequestCounts counts) {
        long end = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        Count counted;
        do {
            clock.advance(RequestCounts.RETRY_AFTER);
            counted = await(counts.add(key));
        } while (counted.requests() == 0 && System.nanoTime() < end);
        assertThat(counted.requests()).isPositive();
    }

    private RequestCounts counts(int port, String password) {
        var redis = new RateLimitProperties.Redis(REDIS.getHost(), port, password, TIMEOUT);
        var counts = new RequestCounts(new RateLimitProperties(WINDOW, 1, 1, 1, List.of(), redis), clock);
        opened.add(counts);
        return counts;
    }

    private void addAtOnce(RequestCounts counts, int requests) {
        Flux.range(0, requests).flatMap(i -> counts.add(key), requests).blockLast(Duration.ofSeconds(20));
    }

    private static Count await(Mono<Count> count) {
        return count.block(Duration.ofSeconds(10));
    }

    private static Duration timeOf(Runnable work) {
        long start = System.nanoTime();
        work.run();
        return Duration.ofNanos(System.nanoTime() - start);
    }

    private static void paused(Runnable work) {
        var docker = DockerClientFactory.lazyClient();
        docker.pauseContainerCmd(REDIS.getContainerId()).exec();
        try {
            work.run();
        } finally {
            docker.unpauseContainerCmd(REDIS.getContainerId()).exec();
        }
    }
}
