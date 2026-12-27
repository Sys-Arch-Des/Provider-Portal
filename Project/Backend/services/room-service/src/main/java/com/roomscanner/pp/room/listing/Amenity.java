package com.roomscanner.pp.room.listing;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.Immutable;

/** One amenity of the fixed list (PP-ROOM-S06). Seeded by Flyway, never changed by the service. */
@Entity
@Immutable
@Table(name = "amenity")
public class Amenity {

    @Id
    @Column(name = "code", length = 32)
    private String code;

    @Column(name = "label", nullable = false, length = 100)
    private String label;

    /** Which SRS list it comes from: {@code ROOM_SRS} or {@code SEARCH_SRS}. */
    @Column(name = "source", nullable = false, length = 16)
    private String source;

    @Column(name = "active", nullable = false)
    private boolean active;

    protected Amenity() {
        // for JPA
    }

    public String getCode() {
        return code;
    }
}
