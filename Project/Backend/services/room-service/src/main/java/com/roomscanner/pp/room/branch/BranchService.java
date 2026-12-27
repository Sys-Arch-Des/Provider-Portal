package com.roomscanner.pp.room.branch;

import com.roomscanner.pp.room.outbox.RoomEventOutbox;
import com.roomscanner.pp.room.shard.RoomDirectory;
import com.roomscanner.pp.room.shard.RoomDirectory.Route;
import com.roomscanner.pp.room.shard.Shards;
import com.roomscanner.pp.room.web.RoomServiceException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** Creates, lists and shows the provider's branches (PP-ROOM-S01). */
@Service
public class BranchService {

    private final RoomDirectory directory;
    private final Shards shards;
    private final CityCatalog cities;
    private final BranchRepository branches;
    private final RoomEventOutbox outbox;

    public BranchService(RoomDirectory directory, Shards shards, CityCatalog cities, BranchRepository branches,
                         RoomEventOutbox outbox) {
        this.directory = directory;
        this.shards = shards;
        this.cities = cities;
        this.branches = branches;
        this.outbox = outbox;
    }

    public BranchView create(UUID providerId, BranchRequest request) {
        ServiceCity city = cities.require(request.cityCode());
        Branch branch = new Branch(UUID.randomUUID(), providerId, request.name().trim(), request.addressLine().trim(),
                optional(request.district()), city, optional(request.postcode()), optional(request.phone()),
                Instant.now().truncatedTo(ChronoUnit.MICROS));
        directory.addBranch(branch.getBranchId(), providerId, city.getCountryCode());
        return shards.write(city.getCountryCode(), () -> {
            branches.ensureProviderSnapshot(providerId);
            branches.saveAndFlush(branch);
            outbox.branchUpserted(branch, city);
            return BranchView.from(branch, city);
        });
    }

    /** The provider's branches, newest first, from the shards of the countries it has branches in. */
    public List<BranchView> list(UUID providerId) {
        return directory.countriesOf(providerId).stream()
                .flatMap(country -> shards.read(country, () -> branches.findByProviderId(providerId)).stream())
                .sorted(Comparator.comparing(Branch::getCreatedAt).reversed())
                .map(this::view)
                .toList();
    }

    public BranchView get(UUID providerId, UUID branchId) {
        Route route = requireOwned(providerId, branchId);
        return view(shards.read(route.countryCode(), () -> load(branchId)));
    }

    /** The branch's route: 404 if there is no such branch, 403 if another provider owns it. Reads no shard. */
    public Route requireOwned(UUID providerId, UUID branchId) {
        Route route = directory.findBranch(branchId).orElseThrow(BranchService::notFound);
        if (!route.providerId().equals(providerId)) {
            throw RoomServiceException.forbidden("This branch belongs to another provider");
        }
        return route;
    }

    /** Loads a branch on the current shard. */
    public Branch load(UUID branchId) {
        return branches.findById(branchId).orElseThrow(BranchService::notFound);
    }

    private BranchView view(Branch branch) {
        return BranchView.from(branch, cities.require(branch.getCityCode()));
    }

    /** Trimmed, or null when blank. */
    private static String optional(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static RoomServiceException notFound() {
        return RoomServiceException.notFound("Branch not found");
    }
}
