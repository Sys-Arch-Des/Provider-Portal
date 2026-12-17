package com.roomscanner.pp.room.branch;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** One agreed city of the sub-region. Seeded by Flyway, never changed by the service. */
@Entity
@Immutable
@Table(name = "service_city")
public class ServiceCity {

    @Id
    @Column(name = "city_code", length = 32)
    private String cityCode;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "country_code", nullable = false, length = 2)
    private String countryCode;

    @Column(name = "name", nullable = false, length = 100)
    private String name;

    @Column(name = "timezone", nullable = false, length = 64)
    private String timezone;

    /** The currency of every room price in this city. */
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "currency", nullable = false, length = 3)
    private String currency;

    protected ServiceCity() {
        // for JPA
    }

    public String getCityCode() {
        return cityCode;
    }

    public String getCountryCode() {
        return countryCode;
    }

    public String getName() {
        return name;
    }

    public String getTimezone() {
        return timezone;
    }

    public String getCurrency() {
        return currency;
    }
}
