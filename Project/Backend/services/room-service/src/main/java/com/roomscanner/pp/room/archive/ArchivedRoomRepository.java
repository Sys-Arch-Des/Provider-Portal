package com.roomscanner.pp.room.archive;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.roomscanner.pp.room.listing.Money;
import com.roomscanner.pp.room.listing.RoomType;
import com.roomscanner.pp.room.listing.RoomView;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Reads {@code room_archive} on the current shard. Use it inside {@code Shards.read}: it goes through the routing
 * DataSource, like the JPA repositories.
 *
 * <p>{@code snapshot} holds the room as {@link RoomView} JSON, the same shape as {@code GET /api/v1/rooms/{roomId}},
 * taken when the room was archived.
 */
@Repository
class ArchivedRoomRepository {

    private final JdbcClient shard;
    private final ObjectMapper json;

    ArchivedRoomRepository(DataSource routingDataSource, ObjectMapper json) {
        this.shard = JdbcClient.create(routingDataSource);
        this.json = json;
    }

    /** The branch's archived rooms, most recently archived first. */
    List<ArchivedRoomSummary> findByBranch(UUID branchId) {
        return shard.sql("""
                        SELECT room_id, branch_id, name, room_type, price_per_night_minor, currency, archived_at
                        FROM room_archive WHERE branch_id = ? ORDER BY archived_at DESC""")
                .param(branchId)
                .query(ArchivedRoomRepository::summary)
                .list();
    }

    Optional<ArchivedRoomDetail> findById(UUID roomId) {
        return shard.sql("SELECT snapshot, archived_at, reason FROM room_archive WHERE room_id = ?")
                .param(roomId)
                .query((rs, row) -> new ArchivedRoomDetail(room(rs.getString("snapshot")),
                        rs.getTimestamp("archived_at").toInstant(), rs.getString("reason")))
                .optional();
    }

    private static ArchivedRoomSummary summary(ResultSet rs, int row) throws SQLException {
        return new ArchivedRoomSummary(rs.getObject("room_id", UUID.class), rs.getObject("branch_id", UUID.class),
                rs.getString("name"), RoomType.valueOf(rs.getString("room_type")),
                new Money(rs.getLong("price_per_night_minor"), rs.getString("currency")),
                rs.getTimestamp("archived_at").toInstant());
    }

    private RoomView room(String snapshot) {
        try {
            return json.readValue(snapshot, RoomView.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("room_archive.snapshot is not a room", e);
        }
    }
}
