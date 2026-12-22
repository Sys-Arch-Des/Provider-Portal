package com.roomscanner.pp.rating.service;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The clock the cache and the request log use, so tests can move time on (M2-38c). */
@Configuration
class RatingClock {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }
}
