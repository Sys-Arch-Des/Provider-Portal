package com.roomscanner.pp.booking.room;

import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.ExponentialBackOff;

@Configuration
class RoomEventErrorHandling {

    /**
     * A room event that fails because a database is down is tried again, with the wait doubling from `retry.initial` (1 s) up to `retry.max` (30 s) and without
     * a limit: nothing repairs a room that was skipped until the room is edited again. Data the database refuses
     * (a constraint) cannot succeed later, so that event is logged and skipped and the partition goes on.
     */
    @Bean
    DefaultErrorHandler roomEventErrorHandler(@Value("${booking.room-events.retry.initial}") Duration initial,
            @Value("${booking.room-events.retry.max}") Duration max) {
        ExponentialBackOff backOff = new ExponentialBackOff(initial.toMillis(), 2.0);
        backOff.setMaxInterval(max.toMillis());
        DefaultErrorHandler handler = new DefaultErrorHandler(backOff);
        handler.addNotRetryableExceptions(DataIntegrityViolationException.class);
        return handler;
    }
}
