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
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.ExponentialBackOff;

@Configuration
class RoomEventErrorHandling {

    /**
     * What happens to a room event that fails:
     * <ul>
     *   <li>the database is down or too slow (a connection or timeout error): tried again, with the wait doubling
     *       from {@code retry.initial} (1 s) up to {@code retry.max} (30 s), without a limit. The event is fine and
     *       will work when the database is back; nothing repairs a skipped room until it is edited again;</li>
     *   <li>anything else (a constraint, a bug, bad data): it will fail the same way next time, so it is set aside at
     *       once in room_event_failure, with its payload and the error, and the events behind it go on. A bug in
     *       the code can therefore never stop the partition, and nothing is lost.</li>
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
                DataAccessResourceFailureException.class, true), false);
        return handler;
    }
}
