package com.roomscanner.pp.discount;

import static org.assertj.core.api.Assertions.assertThat;

import com.roomscanner.pp.discount.room.RoomOwners;
import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * #106: the local copy of room owners on a real PostgreSQL (V4). Only a newer sourceVersion changes the owner, and
 * a change of owner removes the old owner's package from the room. The Kafka path is in DiscountQuoteResponderKafkaTest.
 */
@SpringBootTest(properties = {"eureka.client.enabled=false", "discount.responder.enabled=false",
        "discount.room-events.enabled=false"})
@Testcontainers
class RoomOwnersTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired
    RoomOwners owners;

    @Autowired
    JdbcTemplate jdbc;

    private final UUID providerA = UUID.randomUUID();
    private final UUID providerB = UUID.randomUUID();
    private final UUID room = UUID.randomUUID();

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM room_policy");
        jdbc.update("DELETE FROM discount_package");
        jdbc.update("DELETE FROM room_owner");
    }

    @Test
    void onlyANewerVersionChangesTheOwner() {
        assertThat(owners.apply(room, providerA, 2)).isTrue();

        assertThat(owners.apply(room, providerB, 1)).isFalse(); // late, older event
        assertThat(owners.apply(room, providerB, 2)).isFalse(); // same version redelivered
        assertThat(owners.ownerOf(room)).contains(providerA);

        assertThat(owners.apply(room, providerB, 3)).isTrue();
        assertThat(owners.ownerOf(room)).contains(providerB);
        assertThat(owners.ownerOf(UUID.randomUUID())).isEmpty();
    }

    @Test
    void aNewOwnerRemovesTheOldOwnersPackageButASameOwnerUpdateKeepsIt() {
        owners.apply(room, providerA, 1);
        UUID pkg = UUID.randomUUID();
        jdbc.update("INSERT INTO discount_package (package_id, provider_id, name, discount_percent) VALUES (?, ?, 'A', ?)",
                pkg, providerA, new BigDecimal("15.00"));
        jdbc.update("INSERT INTO room_policy (room_id, package_id, provider_id) VALUES (?, ?, ?)", room, pkg, providerA);

        owners.apply(room, providerA, 2); // the room was edited, same owner
        assertThat(policies()).isOne();

        owners.apply(room, providerB, 3); // the room now belongs to B
        assertThat(policies()).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM discount_package WHERE package_id = ?", Integer.class, pkg))
                .isOne(); // the package itself is kept
    }

    private int policies() {
        return jdbc.queryForObject("SELECT count(*) FROM room_policy WHERE room_id = ?", Integer.class, room);
    }
}
