package com.roomscanner.pp.search.room;

import java.time.Duration;
import java.util.Map;

import com.roomscanner.pp.search.shard.SearchDatabaseUnavailableException;
import com.roomscanner.pp.search.shard.SearchDatabases;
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
     * What happens to a room event that fails: while a database is down, it is tried again until it works. Any other
     * failure (an unknown country, a room that changed country, a refused value, a bug) is set aside in
     * room_event_failure, so it does not block the events after it. Spring Boot gives this handler to every listener of
     * the service, so rating events on pp.rating.events (M2-64) and profile events on pp.profile.events (M2-67) are
     * handled the same way; the row's topic tells them apart.
     */
    @Bean
    DefaultErrorHandler roomEventErrorHandler(SearchDatabases databases,
            @Value("${search.room-events.retry.initial}") Duration initial,
            @Value("${search.room-events.retry.max}") Duration max) {
        ExponentialBackOff backOff = new ExponentialBackOff(initial.toMillis(), 2.0);
        backOff.setMaxInterval(max.toMillis());
        DefaultErrorHandler handler = new DefaultErrorHandler(new RoomEventDeadLetters(databases), backOff);
        handler.setClassifications(Map.of(
                SearchDatabaseUnavailableException.class, true,
                TransientDataAccessException.class, true,
                RecoverableDataAccessException.class, true,
                DataAccessResourceFailureException.class, true), false);
        return handler;
    }
}
