package com.roomscanner.pp.rating.service;

import java.time.Clock;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * The clock the cache and the request log use, so tests can move time on, and the workers that write the cache and
 * the log (M2-38c). Database writes never run on pp-messaging's reply listener thread: a slow or unavailable database
 * must not hold up other replies.
 */
@Configuration
@EnableScheduling
class RatingClock {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean(destroyMethod = "close")
    ExecutorService ratingWorkers() {
        return Executors.newVirtualThreadPerTaskExecutor();
    }
}
