package com.roomscanner.pp.rating.repository;

import com.roomscanner.pp.rating.domain.RatingRequest;
import com.roomscanner.pp.rating.domain.RatingRequestStatus;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface RatingRequestRepository extends JpaRepository<RatingRequest, UUID> {

    /** Requests still pending at a given time, for example ones left PENDING by a restart (tracing only). */
    List<RatingRequest> findByStatusAndNextRetryAtBefore(RatingRequestStatus status, Instant now);
}
