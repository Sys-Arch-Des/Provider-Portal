package com.roomscanner.pp.discount.api;

import com.roomscanner.pp.discount.domain.RoomPolicy;
import java.time.Instant;
import java.util.UUID;

public record RoomPolicyResponse(UUID roomId, UUID packageId, Instant assignedAt) {

    static RoomPolicyResponse from(RoomPolicy policy) {
        return new RoomPolicyResponse(policy.getRoomId(), policy.getPackageId(), policy.getAssignedAt());
    }
}
