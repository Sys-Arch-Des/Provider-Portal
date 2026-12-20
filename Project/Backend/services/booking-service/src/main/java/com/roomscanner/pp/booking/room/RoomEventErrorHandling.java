package com.roomscanner.pp.booking.room;

import java.time.Duration;
import java.util.Map;

import com.roomscanner.pp.booking.shard.BookingDatabases;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.ExponentialBackOff;

@Configuration
class RoomEventErrorHandling {

    /**
     * What happens to a room event that fails:
     * <ul>
     *   <li>Retry database availability failures indefinitely with exponential backoff. Spring can report
     *       a read-only shard during failover or a full disk as an uncategorized SQL exception.</li>
     *   <li>Set other failures aside in room_event_failure so a constraint violation or a projector bug
     *       does not block subsequent events.</li>
     * </ul>
     */
    @Bean
    DefaultErrorHandler roomEventErrorHandler(BookingDatabases databases,
            @Value("${booking.room-events.retry.initial}") Duration initial,
            @Value("${booking.room-events.retry.max}") Duration max) {
        ExponentialBackOff backOff = new ExponentialBackOff(initial.toMillis(), 2.0);
        backOff.setMaxInterval(max.toMillis());
        DefaultErrorHandler handler = new DefaultErrorHandler(new RoomEventDeadLetters(databases), backOff);
        handler.setClassifications(Map.of(
                TransientDataAccessException.class, true,
                RecoverableDataAccessException.class, true,
                DataAccessResourceFailureException.class, true,
                UncategorizedSQLException.class, true), false);
        return handler;
    }
}
