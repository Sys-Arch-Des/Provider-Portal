package com.roomscanner.pp.room.listing;

import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

interface AmenityRepository extends JpaRepository<Amenity, String> {

    List<Amenity> findByActiveTrueAndCodeIn(Collection<String> codes);
}
