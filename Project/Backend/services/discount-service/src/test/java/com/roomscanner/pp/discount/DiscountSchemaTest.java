package com.roomscanner.pp.discount;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.roomscanner.pp.discount.domain.DiscountPackage;
import com.roomscanner.pp.discount.domain.PackageStatus;
import com.roomscanner.pp.discount.domain.RoomPolicy;
import com.roomscanner.pp.discount.repository.DiscountPackageRepository;
import com.roomscanner.pp.discount.repository.RoomPolicyRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Starts the app against a real PostgreSQL: Flyway runs V1, Hibernate validates the entities,
 * and the ERD constraints are exercised, including the composite FK from the ERD review.
 */
@SpringBootTest(properties = {"eureka.client.enabled=false", "discount.responder.enabled=false",
        "discount.room-events.enabled=false"})
@Testcontainers
class DiscountSchemaTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired
    DiscountPackageRepository packageRepository;

    @Autowired
    RoomPolicyRepository policyRepository;

    @Autowired
    JdbcTemplate jdbc;

    private final Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
    private final UUID providerA = UUID.randomUUID();
    private final UUID providerB = UUID.randomUUID();
    private final UUID room101 = UUID.randomUUID();
    private final UUID room102 = UUID.randomUUID();
    private UUID packageOfA;
    private UUID packageOfB;

    @BeforeEach
    void seed() {
        jdbc.update("DELETE FROM room_policy");
        jdbc.update("DELETE FROM discount_package");
        packageOfA = packageRepository.saveAndFlush(
                new DiscountPackage(UUID.randomUUID(), providerA, "Summer stay", new BigDecimal("10"), now)).getPackageId();
        packageOfB = packageRepository.saveAndFlush(
                new DiscountPackage(UUID.randomUUID(), providerB, "Weekend saver", new BigDecimal("15"), now)).getPackageId();
    }

    @Test
    void roomUsesAPackageOfTheSameProvider() {
        policyRepository.saveAndFlush(new RoomPolicy(room101, packageOfA, providerA, now));

        assertThat(policyRepository.findByProviderId(providerA))
                .extracting(RoomPolicy::getRoomId)
                .containsExactly(room101);
    }

    @Test
    void roomCannotUseAnotherProvidersPackage() {
        assertThatThrownBy(() -> jdbc.update(
                "INSERT INTO room_policy (room_id, package_id, provider_id) VALUES (?, ?, ?)",
                room102, packageOfB, providerA))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void roomHasAtMostOnePackage() {
        jdbc.update("INSERT INTO room_policy (room_id, package_id, provider_id) VALUES (?, ?, ?)",
                room101, packageOfA, providerA);

        assertThatThrownBy(() -> jdbc.update(
                "INSERT INTO room_policy (room_id, package_id, provider_id) VALUES (?, ?, ?)",
                room101, packageOfA, providerA))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void percentMustBeAboveZeroAndAtMostNinety() {
        for (String percent : new String[] {"0", "90.01", "120"}) {
            assertThatThrownBy(() -> jdbc.update(
                    "INSERT INTO discount_package (package_id, provider_id, name, discount_percent) VALUES (?, ?, 'Bad', ?)",
                    UUID.randomUUID(), providerA, new BigDecimal(percent)))
                    .isInstanceOf(DataIntegrityViolationException.class);
        }
        jdbc.update(
                "INSERT INTO discount_package (package_id, provider_id, name, discount_percent) VALUES (?, ?, 'Edge', ?)",
                UUID.randomUUID(), providerA, new BigDecimal("90"));
    }

    @Test
    void anEndedPackageMayKeepAnOlderHigherPercentage() {
        UUID id = UUID.randomUUID();
        jdbc.update(
                "INSERT INTO discount_package (package_id, provider_id, name, discount_percent, status, cancelled_at)"
                        + " VALUES (?, ?, 'Old', ?, 'CANCELLED', now())",
                id, providerA, new BigDecimal("100"));

        assertThat(packageRepository.findById(id).orElseThrow().getDiscountPercent()).isEqualByComparingTo("100");
    }

    @Test
    void cancellingKeepsTheRow() {
        DiscountPackage pkg = packageRepository.findById(packageOfA).orElseThrow();
        pkg.cancel(now);
        packageRepository.saveAndFlush(pkg);

        DiscountPackage stored = packageRepository.findById(packageOfA).orElseThrow();
        assertThat(stored.getStatus()).isEqualTo(PackageStatus.CANCELLED);
        assertThat(stored.getCancelledAt()).isNotNull();
    }

    @Test
    void cancelledStatusNeedsACancelTime() {
        assertThatThrownBy(() -> jdbc.update(
                "UPDATE discount_package SET status = 'CANCELLED' WHERE package_id = ?", packageOfA))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void statusIsDraftActiveOrCancelled() {
        // V2 adds DRAFT to the CHECK; anything else is refused.
        jdbc.update("UPDATE discount_package SET status = 'DRAFT' WHERE package_id = ?", packageOfA);
        assertThatThrownBy(() -> jdbc.update(
                "UPDATE discount_package SET status = 'ENDED' WHERE package_id = ?", packageOfA))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void packageUsedByARoomCannotBeDeleted() {
        jdbc.update("INSERT INTO room_policy (room_id, package_id, provider_id) VALUES (?, ?, ?)",
                room101, packageOfA, providerA);

        assertThatThrownBy(() -> jdbc.update("DELETE FROM discount_package WHERE package_id = ?", packageOfA))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
