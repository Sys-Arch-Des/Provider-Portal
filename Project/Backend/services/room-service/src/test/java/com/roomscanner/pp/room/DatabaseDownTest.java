package com.roomscanner.pp.room;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.roomscanner.pp.room.shard.RoomDatabases;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.annotation.DirtiesContext;

/**
 * A Room database that can't be reached gives a retryable 503, and the other shard keeps working. The tests close a
 * connection pool, which fails at once like a database that refuses connections does after the pool's timeout. A
 * closed pool can't be reopened, so each test gets a new context.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class DatabaseDownTest extends RoomServiceTestSupport {

    @Autowired
    private RoomDatabases databases;

    @Test
    void aShardThatIsDownGives503AndTheOtherShardStillAnswers() {
        String vietnam = createBranch(alice, "hcmc");
        String usa = createBranch(alice, "new-york");

        ((HikariDataSource) databases.shards().get("VN")).close();

        assertUnavailable(get(alice, "/api/v1/branches/" + vietnam));
        assertThat(get(alice, "/api/v1/branches/" + usa).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void aDirectoryThatIsDownGives503() {
        ((HikariDataSource) databases.directory()).close();

        assertUnavailable(get(alice, "/api/v1/branches"));
    }

    @Test
    void aDatabaseThatIsDownIsReportedWithinSeconds() {
        // Hikari's default would keep a caller waiting 30 s before the 503.
        assertThat(((HikariDataSource) databases.directory()).getConnectionTimeout()).isLessThanOrEqualTo(5_000);
        databases.shards().values().forEach(shard ->
                assertThat(((HikariDataSource) shard).getConnectionTimeout()).isLessThanOrEqualTo(5_000));
    }

    private static void assertUnavailable(ResponseEntity<JsonNode> response) {
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("5");
        assertThat(errorCode(response)).isEqualTo("TEMPORARILY_UNAVAILABLE");
        assertThat(response.getBody().at("/error/retryable").asBoolean()).isTrue();
    }
}
