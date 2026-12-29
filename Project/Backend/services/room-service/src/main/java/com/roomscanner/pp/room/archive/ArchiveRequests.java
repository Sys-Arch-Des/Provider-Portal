package com.roomscanner.pp.room.archive;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** {@code room_archive_request} on the current shard: archives that are not finished. Use it inside {@code Shards}. */
@Repository
class ArchiveRequests {

    private final JdbcClient shard;

    ArchiveRequests(DataSource routingDataSource) {
        this.shard = JdbcClient.create(routingDataSource);
    }

    /** False when an earlier archive of this room is not finished. */
    boolean add(UUID roomId, long version) {
        return shard.sql("INSERT INTO room_archive_request (room_id, version) VALUES (?, ?) ON CONFLICT DO NOTHING")
                .params(roomId, version).update() == 1;
    }

    /** The requested version, locked until the end of the transaction. */
    Optional<Long> lock(UUID roomId) {
        return shard.sql("SELECT version FROM room_archive_request WHERE room_id = ? FOR UPDATE")
                .param(roomId).query(Long.class).optional();
    }

    void remove(UUID roomId) {
        shard.sql("DELETE FROM room_archive_request WHERE room_id = ?").param(roomId).update();
    }

    List<UUID> olderThan(Duration age) {
        return shard.sql("SELECT room_id FROM room_archive_request WHERE requested_at < now() - make_interval(secs => ?)")
                .param(age.toSeconds()).query(UUID.class).list();
    }
}
