package com.roomscanner.pp.search.request;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

@Configuration
class SearchRequestConfiguration {

    static final int MAX_RUNNING_SEARCHES = 64;

    /**
     * Searches do not run on the Kafka listener thread, so a slow one does not hold up the next. There is no queue: a
     * search that waited in one could answer after CP's 5 s (D1). When every thread is busy, CP gets
     * {@code TEMPORARILY_UNAVAILABLE} at once. The database pools are the real limit.
     */
    @Bean
    ThreadPoolTaskExecutor searchPool() {
        var pool = new ThreadPoolTaskExecutor();
        pool.setThreadNamePrefix("search-");
        pool.setMaxPoolSize(MAX_RUNNING_SEARCHES);
        pool.setQueueCapacity(0);
        return pool;
    }
}
