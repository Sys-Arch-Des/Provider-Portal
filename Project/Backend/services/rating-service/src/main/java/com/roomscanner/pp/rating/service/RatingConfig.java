package com.roomscanner.pp.rating.service;

import java.time.Clock;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * The Rating Service's own beans (M2-38c): the clock the cache and the request log use, so tests can move time on;
 * the workers that write the cache and the log, so database writes never run on pp-messaging's reply listener thread;
 * and scheduling for the request-log cleanup.
 */
@Configuration
@EnableScheduling
class RatingConfig {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean(destroyMethod = "close")
    ExecutorService ratingWorkers() {
        return Executors.newVirtualThreadPerTaskExecutor();
    }
}
