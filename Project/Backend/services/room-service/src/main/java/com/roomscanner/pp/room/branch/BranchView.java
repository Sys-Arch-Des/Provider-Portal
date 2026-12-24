package com.roomscanner.pp.room.branch;

import java.time.Instant;
import java.util.UUID;

public record BranchView(
        UUID branchId,
        String name,
        String addressLine,
        String district,
        String cityCode,
        String cityName,
        String countryCode,
        String postcode,
        String phone,
        long version,
        Instant createdAt,
        Instant updatedAt) {

    static BranchView from(Branch branch, ServiceCity city) {
        return new BranchView(branch.getBranchId(), branch.getName(), branch.getAddressLine(), branch.getDistrict(), branch.getCityCode(),
                city.getName(), branch.getCountryCode(), branch.getPostcode(), branch.getPhone(), branch.getVersion(),
                branch.getCreatedAt(), branch.getUpdatedAt());
    }
}
