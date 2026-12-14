package com.roomscanner.pp.rating.repository;

import com.roomscanner.pp.rating.domain.ProviderRatingCache;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ProviderRatingCacheRepository extends JpaRepository<ProviderRatingCache, String> {
}
