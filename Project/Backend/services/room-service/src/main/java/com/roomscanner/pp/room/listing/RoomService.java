package com.roomscanner.pp.room.listing;

import com.roomscanner.pp.room.branch.Branch;
import com.roomscanner.pp.room.branch.BranchService;
import com.roomscanner.pp.room.branch.CityCatalog;
import com.roomscanner.pp.room.branch.ServiceCity;
import com.roomscanner.pp.room.outbox.RoomEventOutbox;
import com.roomscanner.pp.room.shard.RoomDirectory;
import com.roomscanner.pp.room.shard.RoomDirectory.Route;
import com.roomscanner.pp.room.shard.Shards;
import com.roomscanner.pp.room.web.RoomServiceException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** Creates, updates, lists and shows the rooms of a provider's branches (PP-ROOM-S02, S03, S06). */
@Service
public class RoomService {

    private final RoomDirectory directory;
    private final Shards shards;
    private final BranchService branches;
    private final CityCatalog cities;
    private final RoomRepository rooms;
    private final AmenityRepository amenities;
    private final RoomEventOutbox outbox;

    RoomService(RoomDirectory directory, Shards shards, BranchService branches, CityCatalog cities,
                RoomRepository rooms, AmenityRepository amenities, RoomEventOutbox outbox) {
        this.directory = directory;
        this.shards = shards;
        this.branches = branches;
        this.cities = cities;
        this.rooms = rooms;
        this.amenities = amenities;
        this.outbox = outbox;
    }

    public RoomView create(UUID providerId, UUID branchId, RoomRequest request) {
        Route route = branches.requireOwned(providerId, branchId);
        requireDatesInOrder(request);
        UUID roomId = UUID.randomUUID();
        directory.addRoom(roomId, branchId, route.countryCode());
        return shards.write(route.countryCode(), () -> {
            Branch branch = branches.load(branchId);
            ServiceCity city = cities.require(branch.getCityCode());
            Room room = new Room(roomId, branch, request, city.getCurrency(), knownAmenities(request.amenities()),
                    Instant.now().truncatedTo(ChronoUnit.MICROS));
            rooms.saveAndFlush(room);
            outbox.roomUpserted(room, branch, city);
            return RoomView.from(room);
        });
    }

    /**
     * Replaces the room's details if {@code expectedVersion} is still current, and publishes the next version in the
     * same transaction. Two updates at the same moment can both pass the check; the entity's version then lets only
     * one of them commit, and the other gets the same {@code VERSION_CONFLICT} from {@code ApiExceptionHandler}.
     */
    public RoomView update(UUID providerId, UUID roomId, long expectedVersion, RoomRequest request) {
        Route route = requireOwned(providerId, roomId);
        if (request.bookable() == null) {
            throw RoomServiceException.invalid("bookable", "must not be null");
        }
        if (request.amenities() == null) {
            throw RoomServiceException.invalid("amenities", "must not be null");
        }
        requireDatesInOrder(request);
        return shards.write(route.countryCode(), () -> {
            Room room = rooms.findById(roomId).orElseThrow(RoomService::notFound);
            if (room.getVersion() != expectedVersion) {
                throw RoomServiceException.versionConflict();
            }
            // An amenity the room already has may stay after it is retired from the list.
            Set<String> added = new HashSet<>(request.amenities());
            room.getAmenities().forEach(added::remove);
            knownAmenities(added);
            room.update(request, Instant.now().truncatedTo(ChronoUnit.MICROS));
            rooms.saveAndFlush(room);
            Branch branch = branches.load(room.getBranchId());
            outbox.roomUpserted(room, branch, cities.require(branch.getCityCode()));
            return RoomView.from(room);
        });
    }

    /** The branch's rooms, newest first. */
    public List<RoomView> list(UUID providerId, UUID branchId) {
        Route route = branches.requireOwned(providerId, branchId);
        return shards.read(route.countryCode(), () -> rooms.findByBranchIdOrderByCreatedAtDesc(branchId).stream()
                .map(RoomView::from).toList());
    }

    public RoomView get(UUID providerId, UUID roomId) {
        Route route = requireOwned(providerId, roomId);
        return shards.read(route.countryCode(),
                () -> rooms.findById(roomId).map(RoomView::from).orElseThrow(RoomService::notFound));
    }

    /** The room's route; 404 when there is no such live room, 403 when it is another provider's. */
    Route requireOwned(UUID providerId, UUID roomId) {
        Route route = directory.findRoom(roomId).orElseThrow(RoomService::notFound);
        if (!route.providerId().equals(providerId)) {
            throw RoomServiceException.forbidden("This room belongs to another provider");
        }
        return route;
    }

    private static void requireDatesInOrder(RoomRequest request) {
        if (request.availableFrom() != null && request.availableUntil() != null
                && request.availableUntil().isBefore(request.availableFrom())) {
            throw RoomServiceException.invalid("availableUntil", "must not be before availableFrom");
        }
    }

    private Set<String> knownAmenities(Set<String> requested) {
        if (requested == null || requested.isEmpty()) {
            return Set.of();
        }
        Set<String> unknown = new TreeSet<>(requested);
        amenities.findByActiveTrueAndCodeIn(requested).forEach(amenity -> unknown.remove(amenity.getCode()));
        if (!unknown.isEmpty()) {
            throw RoomServiceException.invalid("amenities", "has unknown codes: " + String.join(", ", unknown));
        }
        return requested;
    }

    static RoomServiceException notFound() {
        return RoomServiceException.notFound("Room not found");
    }
}
