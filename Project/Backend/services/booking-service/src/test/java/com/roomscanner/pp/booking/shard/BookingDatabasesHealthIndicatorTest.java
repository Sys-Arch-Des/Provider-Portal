package com.roomscanner.pp.booking.shard;

import static org.assertj.core.api.Assertions.assertThat;

import com.roomscanner.pp.booking.BookingDatabasesTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.Status;

class BookingDatabasesHealthIndicatorTest extends BookingDatabasesTestSupport {

    @Test
    void isUpWhenTheDirectoryAndEveryShardAnswer() {
        Health health = new BookingDatabasesHealthIndicator(DATABASES_UNDER_TEST).health();

        assertThat(health.getStatus()).isEqualTo(Status.UP);
        assertThat(health.getDetails()).containsEntry("directory", "UP").containsEntry("shard-1", "UP")
                .containsEntry("shard-2", "UP");
    }

    @Test
    void isDownWhenADatabaseCannotBeReached() {
        BookingDatabases closed = new BookingDatabases(properties());
        closed.close();

        Health health = new BookingDatabasesHealthIndicator(closed).health();

        assertThat(health.getStatus()).isEqualTo(Status.DOWN);
        assertThat(health.getDetails()).containsEntry("directory", "DOWN");
    }
}
