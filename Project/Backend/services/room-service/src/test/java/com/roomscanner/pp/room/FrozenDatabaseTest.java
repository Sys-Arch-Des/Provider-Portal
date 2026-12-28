package com.roomscanner.pp.room;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.jdbc.core.ConnectionCallback;

/**
 * A Room database that accepts connections and then does not answer gives a retryable 503 in seconds (#308, point 19).
 * The limits are the ones in {@code RoomDatabases}, not test values.
 */
class FrozenDatabaseTest extends RoomServiceTestSupport {

    /** 3 s for a connection or an answer, 1 s to check a pooled connection, and some time for a slow machine. */
    private static final Duration LIMIT = Duration.ofSeconds(6);

    @LocalServerPort
    private int port;

    /** The usual test client sends a request again after a 503, which would hide how long the first answer took. */
    @BeforeEach
    void useAClientThatDoesNotRetry() {
        rest = new TestRestTemplate(new RestTemplateBuilder().rootUri("http://localhost:" + port)
                .requestFactory(SimpleClientHttpRequestFactory.class));
    }

    @Test
    void aFrozenServerGives503AndTheServiceRecovers() throws Exception {
        String branch = createBranch(alice, "hcmc");
        var docker = POSTGRES.getDockerClient();
        docker.pauseContainerCmd(POSTGRES.getContainerId()).exec();
        try {
            assertUnavailableInTime(() -> get(alice, "/api/v1/branches/" + branch)); // its connections are in the pool
            assertUnavailableInTime(() -> get(alice, "/api/v1/branches/" + branch));
        } finally {
            docker.unpauseContainerCmd(POSTGRES.getContainerId()).exec();
        }

        long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        HttpStatus status;
        do {
            status = (HttpStatus) get(alice, "/api/v1/branches/" + branch).getStatusCode();
        } while (status != HttpStatus.OK && System.nanoTime() < deadline);
        assertThat(status).isEqualTo(HttpStatus.OK);
    }

    @ParameterizedTest
    @ValueSource(strings = {"room", "room_amenity"}) // the amenities are loaded lazily, outside a repository call
    void aShardThatStopsAnsweringInAQueryGives503AndTheOtherShardStillAnswers(String table) {
        String vietnam = createRoom("hcmc");
        String usa = createRoom("new-york");

        shard("VN").execute((ConnectionCallback<Void>) blocker -> {
            blocker.setAutoCommit(false);
            try (var statement = blocker.createStatement()) {
                statement.execute("LOCK TABLE " + table + " IN ACCESS EXCLUSIVE MODE");
                assertUnavailableInTime(() -> get(alice, "/api/v1/rooms/" + vietnam));
                assertThat(get(alice, "/api/v1/rooms/" + usa).getStatusCode()).isEqualTo(HttpStatus.OK);
            } finally {
                blocker.rollback();
                blocker.setAutoCommit(true);
            }
            return null;
        });

        assertThat(get(alice, "/api/v1/rooms/" + vietnam).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void aShardThatStopsAnsweringInACommitGives503() {
        String branch = createBranch(alice, "hcmc");
        shard("VN").execute("""
                CREATE FUNCTION slow_commit() RETURNS trigger LANGUAGE plpgsql AS
                $$ BEGIN PERFORM pg_sleep(8); RETURN NULL; END $$""");
        shard("VN").execute("""
                CREATE CONSTRAINT TRIGGER slow_commit AFTER INSERT ON room
                DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION slow_commit()""");
        try {
            assertUnavailableInTime(() -> post(alice, "/api/v1/branches/" + branch + "/rooms", room()));
        } finally {
            // The abandoned commit still runs in PostgreSQL and holds the table.
            shard("VN").execute("SELECT pg_terminate_backend(pid) FROM pg_stat_activity"
                    + " WHERE datname = 'room_vn' AND wait_event = 'PgSleep'");
            shard("VN").execute("DROP FUNCTION slow_commit() CASCADE");
        }
    }

    private String createRoom(String city) {
        return post(alice, "/api/v1/branches/" + createBranch(alice, city) + "/rooms", room())
                .getBody().get("roomId").asText();
    }

    private static void assertUnavailableInTime(Supplier<ResponseEntity<JsonNode>> request) {
        // In a thread of its own, so a request that never ends fails the test instead of stopping the build.
        CompletableFuture<ResponseEntity<JsonNode>> answer = CompletableFuture.supplyAsync(request);
        assertThat(answer).succeedsWithin(LIMIT);
        ResponseEntity<JsonNode> response = answer.join();

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("5");
        assertThat(errorCode(response)).isEqualTo("TEMPORARILY_UNAVAILABLE");
        assertThat(response.getBody().at("/error/retryable").asBoolean()).isTrue();
    }
}
