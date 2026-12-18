package com.roomscanner.pp.room.outbox;

import com.roomscanner.pp.room.branch.Branch;
import com.roomscanner.pp.room.branch.ServiceCity;
import java.time.Instant;
import java.util.UUID;

/** Payload of {@code branch.upserted}: the whole branch. Consumers keep the highest {@code sourceVersion}. */
record BranchUpserted(
        UUID branchId,
        UUID providerId,
        String name,
        String address,
        String cityCode,
        String countryCode,
        String postcode,
        String timezone,
        long sourceVersion,
        Instant updatedAt) {

    static final String TYPE = "branch.upserted";

    static BranchUpserted of(Branch branch, ServiceCity city) {
        return new BranchUpserted(branch.getBranchId(), branch.getProviderId(), branch.getName(),
                branch.getAddressLine(), branch.getCityCode(), branch.getCountryCode(), branch.getPostcode(),
                city.getTimezone(), branch.getVersion(), branch.getUpdatedAt());
    }
}
