package com.roomscanner.pp.rating.refresh;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.ListenerExecutionFailedException;

/**
 * A room event whose provider cannot be saved because the Rating DB is down must be tried again, never skipped:
 * a provider whose only room event arrives during an outage would otherwise never be refreshed. Anything else is
 * skipped at once. {@code handleOne} answers {@code false} for "try the record again" and {@code true} for "skipped".
 */
class RoomEventErrorHandlingTest {

    private final DefaultErrorHandler handler =
            new RoomEventErrorHandling().roomEventErrorHandler(Duration.ofMillis(1), Duration.ofMillis(1));
    private final ConsumerRecord<String, String> event =
            new ConsumerRecord<>("pp.room.events", 0, 7L, "room-1", "{\"type\":\"room.upserted\"}");

    @Test
    void anEventIsTriedAgainTwentyTimesInARowWhileTheDatabaseIsDown() {
        Exception databaseDown = new ListenerExecutionFailedException("listener failed",
                new DataAccessResourceFailureException("Rating DB is down"));

        for (int attempt = 1; attempt <= 20; attempt++) {
            assertThat(handler.handleOne(databaseDown, event, null, null)).as("attempt %d skipped", attempt).isFalse();
        }
    }

    @Test
    void anyOtherFailureIsSkippedAtOnce() {
        Exception badMessage = new ListenerExecutionFailedException("listener failed",
                new IllegalArgumentException("not a room event"));

        assertThat(handler.handleOne(badMessage, event, null, null)).isTrue();
    }
}
