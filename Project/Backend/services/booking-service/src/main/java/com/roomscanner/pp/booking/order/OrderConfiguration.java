package com.roomscanner.pp.booking.order;

import com.roomscanner.pp.booking.quote.HoldExpiry;
import com.roomscanner.pp.booking.shard.BookingDatabases;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

@Configuration
class OrderConfiguration {

    static final int MAX_RUNNING_ORDERS = 64;

    /**
     * Paid orders, their lookups (PP-06b), a customer's list (PP-06a), cancellations (PP-05) and releases (PP-10) have
     * their own threads: quotes that wait for CP cannot use them up, and a stuck shard cannot hold the Kafka listener.
     * They need only the databases, so they end quickly and the database pools are the real limit. No queue and the
     * same stop behaviour as {@code quotePool}; see there for the reasons.
     */
    @Bean
    ThreadPoolTaskExecutor orderPool() {
        var pool = new ThreadPoolTaskExecutor();
        pool.setThreadNamePrefix("order-");
        pool.setMaxPoolSize(MAX_RUNNING_ORDERS);
        pool.setQueueCapacity(0);
        return pool;
    }

    @Bean
    OrderService orderService(OrderDirectory directory, BookingDatabases databases, HoldExpiry holds) {
        return new OrderService(directory, databases, holds, new ReservationWriter());
    }
}
