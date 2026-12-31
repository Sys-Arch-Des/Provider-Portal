package com.roomscanner.pp.booking.room;

import java.time.Duration;
import java.util.Map;

import com.roomscanner.pp.booking.shard.BookingDatabases;
import com.roomscanner.pp.booking.shard.ShardUnavailableException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.transaction.TransactionException;
import org.springframework.util.backoff.ExponentialBackOff;

@Configuration
class RoomEventErrorHandling {

    /**
     * What happens to a message that fails, for every {@code @KafkaListener} of this service (room events and the
     * results of money returns):
     * <ul>
     *   <li>Retry database availability failures indefinitely with exponential backoff. An uncategorized SQL
     *       exception is retried only when its SQL state is temporary (the listeners convert it, see
     *       TemporarySqlStates); a deterministic SQL error is set aside like any other failure.</li>
     *   <li>Retry a message for a shard this copy does not know in the same way. The copy still runs with the settings
     *       from before the shard was added, and the message is applied after a restart with the new ones (M2-74).</li>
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
                TransactionException.class, true, // could not start or commit
                ShardUnavailableException.class, true), false);
        return handler;
    }
}
