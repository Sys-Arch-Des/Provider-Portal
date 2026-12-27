package com.roomscanner.pp.discount.room;

import java.time.Duration;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.ListenerExecutionFailedException;
import org.springframework.util.backoff.ExponentialBackOff;

/**
 * What happens to a room event that fails (#106 review, same rule as Booking's {@code RoomEventErrorHandling}).
 * Spring Kafka's default would try 10 times and then commit past the event, so a short database outage would leave
 * the room without an owner and its real owner would get 404 until the room is edited again.
 *
 * <ul>
 *   <li>the database is down or busy ({@link RoomEventOutage}: no connection, a connection lost mid-transaction, a
 *       timeout, a deadlock, a read-only failover; see {@link DatabaseOutage}): tried again, the wait doubling from
 *       {@code retry.initial} (1 s) up to {@code retry.max} (30 s), without a limit, with a warning every 10 tries.
 *       The event is fine and works once the database is back;</li>
 *   <li>anything else (a bug, a constraint): it would fail the same way every time, so it is logged and skipped, and
 *       the events behind it go on. Bad messages and other event types never get here: the listener drops them.</li>
 * </ul>
 *
 * <p>Only the {@code @KafkaListener} containers use this handler; pp-messaging's quote responder has its own.
 */
@Configuration
class RoomEventErrorHandling {

    private static final Logger log = LoggerFactory.getLogger(RoomEventErrorHandling.class);

    @Bean
    DefaultErrorHandler roomEventErrorHandler(@Value("${discount.room-events.retry.initial}") Duration initial,
                                              @Value("${discount.room-events.retry.max}") Duration max) {
        ExponentialBackOff backOff = new ExponentialBackOff(initial.toMillis(), 2.0);
        backOff.setMaxInterval(max.toMillis());
        // Class names only: a database message can carry the event's values.
        DefaultErrorHandler handler = new DefaultErrorHandler((record, failure) -> log.error(
                "Skipped room event at {}-{}@{} ({} caused by {})", record.topic(), record.partition(), record.offset(),
                topLevel(failure).getClass().getSimpleName(), rootCause(failure).getClass().getSimpleName()), backOff);
        handler.setClassifications(Map.of(RoomEventOutage.class, true), false);
        handler.setRetryListeners((record, failure, attempt) -> {
            // The handler also calls this once for a failure that is not an outage, just before skipping it.
            if (topLevel(failure) instanceof RoomEventOutage && attempt % 10 == 1) {
                log.warn("Room event at {}-{}@{} not applied yet, database unavailable (attempt {}, {})",
                        record.topic(), record.partition(), record.offset(), attempt,
                        rootCause(failure).getClass().getSimpleName());
            }
        });
        return handler;
    }

    /** The listener's own exception, below Spring Kafka's ListenerExecutionFailedException. */
    private static Throwable topLevel(Throwable failure) {
        return failure instanceof ListenerExecutionFailedException && failure.getCause() != null
                ? failure.getCause() : failure;
    }

    private static Throwable rootCause(Throwable failure) {
        Throwable cause = failure;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        return cause;
    }
}
