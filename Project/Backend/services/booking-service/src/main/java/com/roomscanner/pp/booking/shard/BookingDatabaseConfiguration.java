package com.roomscanner.pp.booking.shard;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class BookingDatabaseConfiguration {

    @Bean
    BookingDatabases bookingDatabases(BookingDatabaseProperties properties) {
        return new BookingDatabases(properties);
    }

    @Bean
    ShardRouter shardRouter(BookingDatabases databases) {
        return new ShardRouter(databases);
    }
}
