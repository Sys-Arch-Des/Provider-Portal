package com.roomscanner.pp.discount.room;

import com.roomscanner.pp.discount.repository.RoomPolicyRepository;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * The local copy of who owns each room (#106) and whether it is archived (#201), kept from {@code room.upserted}
 * events. The Room Service is the source of truth; this copy only lets Discount refuse a package on a room that is
 * not the provider's, or that is archived.
 */
@Repository
public class RoomOwners {

    private final JdbcTemplate jdbc;
    private final RoomPolicyRepository policies;

    RoomOwners(JdbcTemplate jdbc, RoomPolicyRepository policies) {
        this.jdbc = jdbc;
        this.policies = policies;
    }

    /** The room's owner, if a room event has arrived for it, also when the room is archived. */
    public Optional<UUID> ownerOf(UUID roomId) {
        return first(jdbc.queryForList("SELECT provider_id FROM room_owner WHERE room_id = ?", UUID.class, roomId));
    }

    /**
     * Same as {@link #ownerOf}, but holds a share lock until the caller's transaction ends, so a room event that
     * changes the owner waits for an assign that checked the old owner.
     */
    public Optional<UUID> lockOwnerOf(UUID roomId) {
        return first(jdbc.queryForList("SELECT provider_id FROM room_owner WHERE room_id = ? FOR SHARE",
                UUID.class, roomId));
    }

    /**
     * Applies one room event. Only a newer {@code sourceVersion} changes the row, so a redelivered or late event is
     * harmless. In the same transaction: if the owner changed, a package the old owner had put on the room is
     * removed, so one provider's percentage is never left on another provider's room; if the room is archived
     * ({@code active} false, #201), its package is removed, so an archived room is never listed or quoted as
     * discounted. A newer ACTIVE event restores the room without its old package: the provider gives it one again.
     *
     * @return {@code true} if the event was newer than what was stored
     */
    @Transactional
    public boolean apply(UUID roomId, UUID providerId, long sourceVersion, boolean active) {
        int changed = jdbc.update("""
                INSERT INTO room_owner (room_id, provider_id, source_version, archived, updated_at)
                VALUES (?, ?, ?, ?, now())
                ON CONFLICT (room_id) DO UPDATE
                    SET provider_id = EXCLUDED.provider_id, source_version = EXCLUDED.source_version,
                        archived = EXCLUDED.archived, updated_at = now()
                    WHERE room_owner.source_version < EXCLUDED.source_version
                """, roomId, providerId, sourceVersion, !active);
        if (changed == 0) {
            return false;
        }
        if (active) {
            policies.deleteForOtherProviders(roomId, providerId);
        } else {
            policies.deleteByRoomId(roomId);
        }
        return true;
    }

    /**
     * Whether the newest event for the room says it is archived. Called after {@link #lockOwnerOf} in the same
     * transaction, so an archive event waits for an assign that saw the room live, and then removes its package.
     */
    public boolean isArchived(UUID roomId) {
        return Boolean.TRUE.equals(first(jdbc.queryForList(
                "SELECT archived FROM room_owner WHERE room_id = ?", Boolean.class, roomId)).orElse(false));
    }

    private static <T> Optional<T> first(List<T> rows) {
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }
}
