package com.roomscanner.pp.booking.quote;

import java.time.Clock;

import com.roomscanner.pp.booking.shard.BookingDatabases;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

@Configuration
class QuoteConfiguration {

    static final int MAX_RUNNING_QUOTES = 64;

    /**
     * Quotes wait about 3 s at most for CP-04 and the Discount Service, so they do not run on the Kafka listener
     * thread. The threads mostly wait, and an idle one ends after a minute, so the limit leaves room for a burst; the
     * database pools limit the work on the databases. There is no queue: a quote that waited in one could answer after
     * CP's 5 s. When every thread is busy, CP gets {@code TEMPORARILY_UNAVAILABLE} at once.
     *
     * <p>On stop, new quotes are refused and Spring waits for the running ones before it closes the databases, so no
     * quote is cut off in the middle of a hold. Do not set {@code waitForTasksToCompleteOnShutdown}: it turns this
     * wait off.
     */
    @Bean
    ThreadPoolTaskExecutor quotePool() {
        var pool = new ThreadPoolTaskExecutor();
        pool.setThreadNamePrefix("quote-");
        pool.setMaxPoolSize(MAX_RUNNING_QUOTES);
        pool.setQueueCapacity(0);
        return pool;
    }

    @Bean
    QuoteService quoteService(QuoteDirectory directory, BookingDatabases databases, MembershipClient memberships,
            DiscountClient discounts) {
        return new QuoteService(directory, databases, memberships::lookUp, discounts::lookUp,
                (shard, request, route, discount) -> new QuoteHoldWriter(shard).hold(route.branchId(), request, discount),
                Clock.systemUTC());
    }
}
