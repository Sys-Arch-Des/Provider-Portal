package com.roomscanner.pp.room.outbox;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

interface OutboxRepository extends JpaRepository<OutboxEvent, UUID> {

    List<OutboxEvent> findTop100ByPublishedAtIsNullOrderByCreatedAt();

    /** Lets one instance at a time publish this shard's events, so they leave in order. Released at transaction end. */
    @Query(nativeQuery = true, value = "SELECT pg_try_advisory_xact_lock(hashtext('room-outbox-relay'))")
    boolean tryLockRelay();
}
