package com.roomscanner.pp.rating.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * Latest rating statistics CP calculated for one provider. PP never recalculates them;
 * after {@code expiresAt} PP asks CP again (PP-RATING-S01, U01).
 */
@Entity
@Table(name = "provider_rating_cache")
public class ProviderRatingCache {

    @Id
    @Column(name = "provider_id", columnDefinition = "uuid")
    private UUID providerId;

    /** Null when the provider has no ratings yet. */
    @Column(name = "overall_average", columnDefinition = "numeric(3,2)")
    private BigDecimal overallAverage;

    @Column(name = "overall_count", nullable = false, columnDefinition = "integer")
    private int overallCount;

    /** CP's subcategory statistics and preset options, stored as CP sent them (PP-RATING-M01). */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "statistics", nullable = false, columnDefinition = "jsonb")
    private String statistics;

    /** Latest comments from CP (CP-03), shown on the provider's rating page; not kept as reviews. */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "comments", nullable = false, columnDefinition = "jsonb")
    private String comments;

    @Column(name = "fetched_at", nullable = false, columnDefinition = "timestamptz")
    private Instant fetchedAt;

    @Column(name = "expires_at", nullable = false, columnDefinition = "timestamptz")
    private Instant expiresAt;

    protected ProviderRatingCache() {
        // for JPA
    }

    public ProviderRatingCache(UUID providerId, BigDecimal overallAverage, int overallCount,
                               String statistics, String comments, Instant fetchedAt, Instant expiresAt) {
        this.providerId = providerId;
        this.overallAverage = overallAverage;
        this.overallCount = overallCount;
        this.statistics = statistics;
        this.comments = comments;
        this.fetchedAt = fetchedAt;
        this.expiresAt = expiresAt;
    }

    public boolean isFresh(Instant now) {
        return now.isBefore(expiresAt);
    }

    public UUID getProviderId() {
        return providerId;
    }

    public BigDecimal getOverallAverage() {
        return overallAverage;
    }

    public int getOverallCount() {
        return overallCount;
    }

    public String getStatistics() {
        return statistics;
    }

    public String getComments() {
        return comments;
    }

    public Instant getFetchedAt() {
        return fetchedAt;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }
}
