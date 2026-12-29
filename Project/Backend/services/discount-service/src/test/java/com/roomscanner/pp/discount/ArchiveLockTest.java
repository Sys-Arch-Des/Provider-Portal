package com.roomscanner.pp.discount;

import static org.assertj.core.api.Assertions.assertThat;

import com.roomscanner.pp.discount.room.RoomOwners;
import com.roomscanner.pp.discount.service.DiscountException;
import com.roomscanner.pp.discount.service.DiscountService;
import java.math.BigDecimal;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * #201 review: an assign and an archive of the same room at the same time. {@code assignPackage} reads the room with
 * {@code FOR SHARE} ({@link RoomOwners#lockOwnerOf}), so the two wait for each other, and an archived room never
 * keeps a package. Each test holds one transaction open, checks in PostgreSQL that the other one waits for its lock,
 * then commits. Without {@code FOR SHARE} nothing waits and both tests fail.
 */
@SpringBootTest(properties = {"eureka.client.enabled=false", "discount.responder.enabled=false",
        "discount.room-events.enabled=false"})
@Testcontainers
@Timeout(60)
class ArchiveLockTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired
    DiscountService discounts;

    @Autowired
    RoomOwners owners;

    @Autowired
    PlatformTransactionManager transactions;

    @Autowired
    JdbcTemplate jdbc;

    private final ExecutorService threads = Executors.newFixedThreadPool(2);
    private final CountDownLatch commit = new CountDownLatch(1);
    private final UUID provider = UUID.randomUUID();
    private final UUID room = UUID.randomUUID();
    private UUID pkg;

    @BeforeEach
    void liveRoomAndActivePackage() {
        jdbc.update("DELETE FROM room_policy");
        jdbc.update("DELETE FROM discount_package");
        jdbc.update("DELETE FROM room_owner");
        owners.apply(room, provider, 1, true);
        pkg = UUID.randomUUID();
        jdbc.update("INSERT INTO discount_package (package_id, provider_id, name, discount_percent, status) "
                + "VALUES (?, ?, 'Tet', ?, 'ACTIVE')", pkg, provider, new BigDecimal("15.00"));
    }

    @AfterEach
    void stopThreads() {
        commit.countDown();
        threads.shutdownNow();
    }

    @Test
    void anArchiveWaitsForAnAssignThatIsNotCommittedYetAndThenRemovesItsPackage() throws Exception {
        CompletableFuture<Void> assign = inOpenTransaction(() -> discounts.assignPackage(provider, room, pkg));
        awaitOpenTransaction();

        CompletableFuture<Boolean> archive = CompletableFuture.supplyAsync(
                () -> owners.apply(room, provider, 2, false), threads);
        awaitLockWait();
        assertThat(archive).isNotDone();

        commit.countDown();
        assign.get(10, TimeUnit.SECONDS);
        assertThat(archive.get(10, TimeUnit.SECONDS)).isTrue();

        assertThat(owners.isArchived(room)).isTrue();
        assertThat(policies()).as("the archived room keeps no package").isZero();
    }

    @Test
    void anAssignWaitsForAnArchiveAndThenGets409RoomArchived() throws Exception {
        CompletableFuture<Void> archive = inOpenTransaction(() -> owners.apply(room, provider, 2, false));
        awaitOpenTransaction();

        CompletableFuture<?> assign = CompletableFuture.supplyAsync(
                () -> discounts.assignPackage(provider, room, pkg), threads);
        awaitLockWait();
        assertThat(assign).isNotDone();

        commit.countDown();
        archive.get(10, TimeUnit.SECONDS);
        assertThat(refusalOf(assign)).isInstanceOfSatisfying(DiscountException.class,
                refused -> assertThat(refused.getCode()).isEqualTo("ROOM_ARCHIVED"));
        assertThat(policies()).isZero();
    }

    // ---- Helpers ----

    private final CountDownLatch opened = new CountDownLatch(1);

    /** Runs the work in a transaction that commits only when {@link #commit} is released. */
    private CompletableFuture<Void> inOpenTransaction(Runnable work) {
        return CompletableFuture.runAsync(() -> new TransactionTemplate(transactions).executeWithoutResult(status -> {
            work.run();
            opened.countDown();
            try {
                if (!commit.await(30, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("The test never released the transaction");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }), threads);
    }

    private static Throwable refusalOf(CompletableFuture<?> future) throws Exception {
        try {
            future.get(10, TimeUnit.SECONDS);
        } catch (ExecutionException failure) {
            return failure.getCause();
        }
        throw new AssertionError("The assign was not refused");
    }

    private void awaitOpenTransaction() throws InterruptedException {
        assertThat(opened.await(10, TimeUnit.SECONDS)).as("first transaction did its work").isTrue();
    }

    /** Waits until PostgreSQL shows a session of this database waiting for a row lock. */
    private void awaitLockWait() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (lockWaits() == 0 && System.nanoTime() < deadline) {
            Thread.sleep(50);
        }
        assertThat(lockWaits()).as("the second transaction waits for the first one's lock").isPositive();
    }

    private int lockWaits() {
        return jdbc.queryForObject("SELECT count(*) FROM pg_stat_activity WHERE datname = current_database() "
                + "AND wait_event_type = 'Lock'", Integer.class);
    }

    private int policies() {
        return jdbc.queryForObject("SELECT count(*) FROM room_policy WHERE room_id = ?", Integer.class, room);
    }
}
