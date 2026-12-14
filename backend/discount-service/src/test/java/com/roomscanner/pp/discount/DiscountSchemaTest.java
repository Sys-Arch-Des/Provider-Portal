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
@SpringBootTest(properties = "eureka.client.enabled=false")
@Testcontainers
class DiscountSchemaTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired
    DiscountPackageRepository packageRepository;

    @Autowired
    RoomPolicyRepository policyRepository;

    @Autowired
    JdbcTemplate jdbc;

    private final Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
    private UUID packageOfA;
    private UUID packageOfB;

    @BeforeEach
    void seed() {
        jdbc.update("DELETE FROM room_policy");
        jdbc.update("DELETE FROM discount_package");
        packageOfA = packageRepository.saveAndFlush(
                new DiscountPackage(UUID.randomUUID(), "prov-A", "Summer stay", new BigDecimal("10"), now)).getPackageId();
        packageOfB = packageRepository.saveAndFlush(
                new DiscountPackage(UUID.randomUUID(), "prov-B", "Weekend saver", new BigDecimal("15"), now)).getPackageId();
    }

    @Test
    void roomUsesAPackageOfTheSameProvider() {
        policyRepository.saveAndFlush(new RoomPolicy("room-101", packageOfA, "prov-A", now));

        assertThat(policyRepository.findByProviderId("prov-A"))
                .extracting(RoomPolicy::getRoomId)
                .containsExactly("room-101");
    }

    @Test
    void roomCannotUseAnotherProvidersPackage() {
        assertThatThrownBy(() -> jdbc.update(
                "INSERT INTO room_policy (room_id, package_id, provider_id) VALUES (?, ?, ?)",
                "room-102", packageOfB, "prov-A"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void roomHasAtMostOnePackage() {
        jdbc.update("INSERT INTO room_policy (room_id, package_id, provider_id) VALUES (?, ?, ?)",
                "room-101", packageOfA, "prov-A");

        assertThatThrownBy(() -> jdbc.update(
                "INSERT INTO room_policy (room_id, package_id, provider_id) VALUES (?, ?, ?)",
                "room-101", packageOfA, "prov-A"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void percentMustBeAboveZeroAndAtMostOneHundred() {
        for (String percent : new String[] {"0", "120"}) {
            assertThatThrownBy(() -> jdbc.update(
                    "INSERT INTO discount_package (package_id, provider_id, name, discount_percent) VALUES (?, 'prov-A', 'Bad', ?)",
                    UUID.randomUUID(), new BigDecimal(percent)))
                    .isInstanceOf(DataIntegrityViolationException.class);
        }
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
    void packageUsedByARoomCannotBeDeleted() {
        jdbc.update("INSERT INTO room_policy (room_id, package_id, provider_id) VALUES (?, ?, ?)",
                "room-101", packageOfA, "prov-A");

        assertThatThrownBy(() -> jdbc.update("DELETE FROM discount_package WHERE package_id = ?", packageOfA))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
