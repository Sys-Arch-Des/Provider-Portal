package com.roomscanner.pp.rating.refresh;

import java.time.Duration;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessException;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.ExponentialBackOff;

@Configuration
class RoomEventErrorHandling {

    /**
     * A room event whose provider cannot be saved because the Rating DB is down is tried again until it works (1 s
     * doubling to 30 s), so a provider is never left out of the refresh. Anything else is logged and skipped.
     */
    @Bean
    DefaultErrorHandler roomEventErrorHandler(@Value("${rating.room-events.retry.initial:1s}") Duration initial,
                                              @Value("${rating.room-events.retry.max:30s}") Duration max) {
        ExponentialBackOff backOff = new ExponentialBackOff(initial.toMillis(), 2.0);
        backOff.setMaxInterval(max.toMillis());
        DefaultErrorHandler handler = new DefaultErrorHandler(backOff);
        handler.setClassifications(Map.of(DataAccessException.class, true), false);
        return handler;
    }
}
