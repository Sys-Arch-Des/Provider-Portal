package com.roomscanner.pp.room.listing;

import com.roomscanner.pp.room.branch.Branch;
import com.roomscanner.pp.room.shard.AssignedIdEntity;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** One room listing of a branch: {@code quantity} identical rooms sold at one price (PP-ROOM-S02). */
@Entity
@Table(name = "room")
public class Room extends AssignedIdEntity {

    @Id
    @Column(name = "room_id")
    private UUID roomId;

    @Column(name = "branch_id", nullable = false, updatable = false)
    private UUID branchId;

    /** Always the branch's owner; the foreign key checks it. */
    @Column(name = "provider_id", nullable = false, updatable = false)
    private UUID providerId;

    @Column(name = "name", nullable = false, length = 200)
    private String name;

    @JdbcTypeCode(SqlTypes.LONGVARCHAR)
    @Column(name = "description", nullable = false)
    private String description;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "room_type", nullable = false, length = 32)
    private RoomType roomType;

    /** Guests per unit. */
    @Column(name = "max_guests", nullable = false)
    private int maxGuests;

    @Column(name = "quantity", nullable = false)
    private int quantity;

    @Column(name = "price_per_night_minor", nullable = false)
    private long pricePerNightMinor;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "currency", nullable = false, length = 3)
    private String currency;

    /** Null means no limit, also for {@code availableUntil}. */
    @Column(name = "available_from")
    private LocalDate availableFrom;

    @Column(name = "available_until")
    private LocalDate availableUntil;

    /** False pauses sales without deleting the room. */
    @Column(name = "bookable", nullable = false)
    private boolean bookable;

    @ElementCollection
    @CollectionTable(name = "room_amenity", joinColumns = @JoinColumn(name = "room_id"))
    @Column(name = "amenity_code", nullable = false, length = 32)
    private Set<String> amenities = new HashSet<>();

    @OneToMany
    @JoinColumn(name = "room_id", insertable = false, updatable = false)
    @OrderBy("sortOrder")
    private List<RoomImage> images = new ArrayList<>();

    /** Sent as {@code sourceVersion}, so it starts at 1 and grows with every change. */
    @Version
    @Column(name = "version", nullable = false)
    private long version = 1;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Room() {
        // for JPA
    }

    Room(UUID roomId, Branch branch, RoomRequest request, String currency, Collection<String> amenities, Instant now) {
        this.roomId = roomId;
        this.branchId = branch.getBranchId();
        this.providerId = branch.getProviderId();
        this.currency = currency;
        this.bookable = request.bookable() == null || request.bookable();
        this.amenities.addAll(amenities);
        this.createdAt = now;
        setDetails(request, now);
    }

    /**
     * Replaces everything a provider can edit (PP-ROOM-S03). The branch, the owner and the currency never change.
     * The request must have {@code bookable} and {@code amenities}.
     */
    void update(RoomRequest request, Instant now) {
        this.bookable = request.bookable();
        // Only the difference is written, so an amenity that stays keeps its assigned_at.
        this.amenities.retainAll(request.amenities());
        this.amenities.addAll(request.amenities());
        setDetails(request, now);
    }

    private void setDetails(RoomRequest request, Instant now) {
        this.name = request.name().trim();
        this.description = request.description() == null ? "" : request.description().trim();
        this.roomType = request.roomType();
        this.maxGuests = request.maxGuests();
        this.quantity = request.quantity();
        this.pricePerNightMinor = request.pricePerNightMinor();
        this.availableFrom = request.availableFrom();
        this.availableUntil = request.availableUntil();
        this.updatedAt = now;
    }

    @Override
    public UUID getId() {
        return roomId;
    }

    /**
     * A new version without new details: its images changed, or Booking Service must take the room as open again.
     * Readers of room.upserted then see it.
     */
    public void touch(Instant now) {
        this.updatedAt = now;
    }

    public UUID getRoomId() {
        return roomId;
    }

    public UUID getBranchId() {
        return branchId;
    }

    public UUID getProviderId() {
        return providerId;
    }

    public String getName() {
        return name;
    }

    public String getDescription() {
        return description;
    }

    public RoomType getRoomType() {
        return roomType;
    }

    public int getMaxGuests() {
        return maxGuests;
    }

    public int getQuantity() {
        return quantity;
    }

    public Money getPricePerNight() {
        return new Money(pricePerNightMinor, currency);
    }

    public LocalDate getAvailableFrom() {
        return availableFrom;
    }

    public LocalDate getAvailableUntil() {
        return availableUntil;
    }

    public boolean isBookable() {
        return bookable;
    }

    /** Amenity codes in a stable order. */
    public List<String> getAmenities() {
        return amenities.stream().sorted().toList();
    }

    /** Cover first. */
    public List<RoomImage> getImages() {
        return List.copyOf(images);
    }

    public long getVersion() {
        return version;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
