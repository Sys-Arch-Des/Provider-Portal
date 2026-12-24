package com.roomscanner.pp.room.branch;

import com.roomscanner.pp.room.shard.AssignedIdEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** One property at one address. Lives on the shard of its country. */
@Entity
@Table(name = "branch")
public class Branch extends AssignedIdEntity {

    @Id
    @Column(name = "branch_id")
    private UUID branchId;

    @Column(name = "provider_id", nullable = false, updatable = false)
    private UUID providerId;

    @Column(name = "name", nullable = false, length = 200)
    private String name;

    /** The street line. */
    @Column(name = "address_line", nullable = false, length = 300)
    private String addressLine;

    /** Optional. */
    @Column(name = "district", length = 100)
    private String district;

    @Column(name = "city_code", nullable = false, length = 32)
    private String cityCode;

    /** The shard key, taken from the city. */
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "country_code", nullable = false, updatable = false, length = 2)
    private String countryCode;

    /** Optional. */
    @Column(name = "postcode", length = 16)
    private String postcode;

    /** Optional. */
    @Column(name = "phone", length = 32)
    private String phone;

    /** Sent as {@code sourceVersion}, so it starts at 1 and grows with every change. */
    @Version
    @Column(name = "version", nullable = false)
    private long version = 1;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Branch() {
        // for JPA
    }

    public Branch(UUID branchId, UUID providerId, String name, String addressLine, String district, ServiceCity city,
                  String postcode, String phone, Instant now) {
        this.branchId = branchId;
        this.providerId = providerId;
        this.name = name;
        this.addressLine = addressLine;
        this.district = district;
        this.cityCode = city.getCityCode();
        this.countryCode = city.getCountryCode();
        this.postcode = postcode;
        this.phone = phone;
        this.createdAt = now;
        this.updatedAt = now;
    }

    @Override
    public UUID getId() {
        return branchId;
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

    public String getAddressLine() {
        return addressLine;
    }

    public String getDistrict() {
        return district;
    }

    public String getCityCode() {
        return cityCode;
    }

    public String getCountryCode() {
        return countryCode;
    }

    public String getPostcode() {
        return postcode;
    }

    public String getPhone() {
        return phone;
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
