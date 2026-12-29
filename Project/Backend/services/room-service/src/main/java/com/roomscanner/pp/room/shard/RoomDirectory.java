package com.roomscanner.pp.room.shard;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * The Room Directory DB: finds the shard and the owner of a branch or room from its ID.
 *
 * <p>The directory and a shard can't share a transaction, so a route is added <em>before</em> its row. If the shard write
 * then fails, the route points at nothing and the ID is simply not found. The other order could leave a saved branch
 * or room that no request can reach.
 */
@Component
public class RoomDirectory {

    /** Where a branch or room lives and who owns it. */
    public record Route(UUID providerId, String countryCode) {
    }

    private final JdbcClient directory;

    public RoomDirectory(@Qualifier("directoryDataSource") DataSource directory) {
        this.directory = JdbcClient.create(directory);
    }

    public void addBranch(UUID branchId, UUID providerId, String countryCode) {
        directory.sql("INSERT INTO branch_route (branch_id, provider_id, country_code) VALUES (?, ?, ?)")
                .params(branchId, providerId, countryCode).update();
    }

    public void addRoom(UUID roomId, UUID branchId, String countryCode) {
        directory.sql("INSERT INTO room_route (room_id, branch_id, country_code) VALUES (?, ?, ?)")
                .params(roomId, branchId, countryCode).update();
    }

    public Optional<Route> findBranch(UUID branchId) {
        return directory.sql("SELECT provider_id, country_code FROM branch_route WHERE branch_id = ? AND NOT archived")
                .param(branchId).query(Route.class).optional();
    }

    public Optional<Route> findRoom(UUID roomId) {
        return directory.sql("""
                        SELECT b.provider_id, r.country_code
                        FROM room_route r JOIN branch_route b USING (branch_id)
                        WHERE r.room_id = ? AND NOT r.archived""")
                .param(roomId).query(Route.class).optional();
    }

    /** Safe to repeat. */
    public void markRoomArchived(UUID roomId) {
        directory.sql("UPDATE room_route SET archived = true WHERE room_id = ?").param(roomId).update();
    }

    /** An archived room's shard and owner. Its branch may be archived too: the room is still the owner's. */
    public Optional<Route> findArchivedRoom(UUID roomId) {
        return directory.sql("""
                        SELECT b.provider_id, r.country_code
                        FROM room_route r JOIN branch_route b USING (branch_id)
                        WHERE r.room_id = ? AND r.archived""")
                .param(roomId).query(Route.class).optional();
    }

    /** The countries where the provider has branches, so a list reads only those shards. */
    public List<String> countriesOf(UUID providerId) {
        return directory.sql("""
                        SELECT DISTINCT country_code FROM branch_route
                        WHERE provider_id = ? AND NOT archived ORDER BY country_code""")
                .param(providerId).query(String.class).list();
    }
}
