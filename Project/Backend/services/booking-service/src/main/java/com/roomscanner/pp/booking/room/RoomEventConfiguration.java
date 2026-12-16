package com.roomscanner.pp.booking.room;

import com.roomscanner.pp.booking.shard.BookingDatabases;
import com.roomscanner.pp.booking.shard.ShardRouter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class RoomEventConfiguration {

    @Bean
    RoomSnapshotProjector roomSnapshotProjector(BookingDatabases databases, ShardRouter router) {
        return new RoomSnapshotProjector(databases, router);
    }
}
