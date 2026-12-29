package com.roomscanner.pp.room.archive;

import com.roomscanner.pp.room.branch.Branch;
import com.roomscanner.pp.room.branch.BranchService;
import com.roomscanner.pp.room.branch.CityCatalog;
import com.roomscanner.pp.room.branch.ServiceCity;
import com.roomscanner.pp.room.listing.Room;
import com.roomscanner.pp.room.listing.RoomRepository;
import com.roomscanner.pp.room.listing.RoomView;
import com.roomscanner.pp.room.outbox.RoomEventOutbox;
import com.roomscanner.pp.room.shard.RoomDirectory;
import com.roomscanner.pp.room.shard.RoomDirectory.Route;
import com.roomscanner.pp.room.shard.Shards;
import com.roomscanner.pp.room.web.RoomServiceException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Archives a room (PP-ROOM-S04): moves it from {@code room} to {@code room_archive} under the same ID.
 *
 * <p>Booking Service has its own databases, so this takes steps:
 * <ol>
 *   <li>Save the request with the room's version.</li>
 *   <li>Ask Booking. If the room has no active bookings or holds, Booking closes that version for new quotes.</li>
 *   <li>Move the room if it still has that version, with its last {@code room.upserted} in the same transaction.</li>
 *   <li>Settle: mark the route archived and delete the request.</li>
 * </ol>
 * After any other end, settling publishes the room's next version, which opens it in Booking again. That is also needed
 * when Booking did not answer or refused, because a late or repeated question can still close the room. A request that
 * a crash left behind is settled by {@link #settleOldRequests}.
 */
@Service
class RoomArchiver {

    static final String DEFAULT_REASON = "Archived by the provider";

    /** Much longer than one archive takes. */
    private static final Duration ABANDONED_AFTER = Duration.ofMinutes(1);

    private static final Logger log = LoggerFactory.getLogger(RoomArchiver.class);

    private final RoomDirectory directory;
    private final Shards shards;
    private final BranchService branches;
    private final CityCatalog cities;
    private final RoomRepository rooms;
    private final RoomEventOutbox outbox;
    private final ArchivedRoomRepository archive;
    private final ArchiveRequests requests;
    private final ArchiveService archived;
    private final BookingCheck bookings;

    RoomArchiver(RoomDirectory directory, Shards shards, BranchService branches, CityCatalog cities,
                 RoomRepository rooms, RoomEventOutbox outbox, ArchivedRoomRepository archive, ArchiveRequests requests,
                 ArchiveService archived, BookingCheck bookings) {
        this.directory = directory;
        this.shards = shards;
        this.branches = branches;
        this.cities = cities;
        this.rooms = rooms;
        this.outbox = outbox;
        this.archive = archive;
        this.requests = requests;
        this.archived = archived;
        this.bookings = bookings;
    }

    /** Archives the room, or returns it when it is archived already, so a repeat after a lost answer is safe. */
    ArchivedRoomDetail archive(UUID providerId, UUID roomId, String reason) {
        Optional<Route> live = directory.findRoom(roomId);
        if (live.isEmpty()) {
            return archived.get(providerId, roomId);
        }
        Route route = live.get();
        if (!route.providerId().equals(providerId)) {
            throw RoomServiceException.forbidden("This room belongs to another provider");
        }
        String country = route.countryCode();
        Optional<Room> room = shards.write(country, () -> {
            Optional<Room> found = rooms.findById(roomId);
            if (found.isPresent() && !requests.add(roomId, found.get().getVersion())) {
                throw RoomServiceException.archiveInProgress();
            }
            return found;
        });
        if (room.isEmpty()) {
            // Archived a moment ago, and the directory does not say so yet.
            return shards.read(country, () -> archive.findById(roomId))
                    .orElseThrow(() -> RoomServiceException.notFound("Room not found"));
        }
        try {
            long version = room.get().getVersion();
            BookingCheck.Answer answer = bookings.ask(roomId, version);
            if (!answer.closed()) {
                throw answer.activeBookings() > 0 ? RoomServiceException.roomHasBookings(answer.activeBookings())
                        : RoomServiceException.roomBeingBooked();
            }
            return shards.write(country, () -> move(providerId, roomId, version, reason));
        } finally {
            settle(country, roomId);
        }
    }

    private ArchivedRoomDetail move(UUID providerId, UUID roomId, long version, String reason) {
        // Locked before it is read, so a photo or edit saved at this moment is either in the snapshot or refused.
        if (!archive.lockLive(roomId, version)) {
            throw RoomServiceException.versionConflict();
        }
        Room room = rooms.findById(roomId).orElseThrow();
        Instant now = now();
        Branch branch = branches.load(room.getBranchId());
        ServiceCity city = cities.require(branch.getCityCode());
        ArchivedRoomDetail detail = new ArchivedRoomDetail(RoomView.from(room), now,
                reason == null || reason.isBlank() ? DEFAULT_REASON : reason.strip());
        archive.moveToArchive(detail, providerId);
        outbox.roomArchived(room, branch, city, now);
        return detail;
    }

    /** Ends the request of this room. A failure only leaves it for the next run of {@link #settleOldRequests}. */
    private void settle(String country, UUID roomId) {
        try {
            shards.write(country, () -> {
                Optional<Long> version = requests.lock(roomId);
                if (version.isEmpty()) {
                    return null; // settled by the other one
                }
                Optional<Room> live = rooms.findById(roomId);
                if (live.isEmpty()) {
                    // Another database, so before the commit: if the commit fails, the request stays and this repeats.
                    directory.markRoomArchived(roomId);
                } else if (live.get().getVersion() == version.get()) {
                    publishNextVersion(live.get());
                } // else an edit has published a newer version already
                requests.remove(roomId);
                return null;
            });
        } catch (RuntimeException e) {
            log.warn("The archive request of room {} is left for the recovery job: {}", roomId, e.toString());
        }
    }

    private void publishNextVersion(Room room) {
        room.touch(now());
        rooms.saveAndFlush(room);
        Branch branch = branches.load(room.getBranchId());
        outbox.roomUpserted(room, branch, cities.require(branch.getCityCode()));
    }

    /** Settles what a stopped instance or a database outage left behind. */
    @Scheduled(fixedDelayString = "${room.archive.recovery-interval:PT30S}",
            initialDelayString = "${room.archive.recovery-interval:PT30S}")
    void settleOldRequests() {
        for (String country : shards.countries()) {
            try {
                shards.read(country, () -> requests.olderThan(ABANDONED_AFTER)).forEach(room -> settle(country, room));
            } catch (RuntimeException e) {
                log.warn("Could not read the archive requests of {}: {}", country, e.toString());
            }
        }
    }

    private static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }
}
