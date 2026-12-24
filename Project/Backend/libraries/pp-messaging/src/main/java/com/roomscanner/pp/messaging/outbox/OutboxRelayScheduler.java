package com.roomscanner.pp.messaging.outbox;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

/**
 * Runs a service's relays, each on a thread of its own: every {@code pollInterval} a relay publishes until it has
 * nothing more it can send. A service with one database passes one relay, a sharded service one per shard, so a shard
 * whose broker calls stall cannot hold up the others. A relay that throws is tried again at its next tick.
 */
public final class OutboxRelayScheduler implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelayScheduler.class);

    private final List<OutboxRelay> relays;
    private final Duration pollInterval;
    private final int retentionDays;
    private volatile ScheduledExecutorService executor;

    public OutboxRelayScheduler(List<OutboxRelay> relays, Duration pollInterval) {
        this(relays, pollInterval, 0);
    }

    public OutboxRelayScheduler(List<OutboxRelay> relays, Duration pollInterval, int retentionDays) {
        this.retentionDays = retentionDays;
        this.relays = List.copyOf(relays);
        this.pollInterval = pollInterval;
    }

    /** One pass over every relay, one after the other; tests and tools call this, the schedule uses {@link #drain}. */
    public void runOnce() {
        relays.forEach(this::drain);
    }

    private void drain(OutboxRelay relay) {
        try {
            while (relay.publishPending() > 0) {
                // keep going while rows were published: per-key order lets each run send one row per key
            }
        } catch (RuntimeException e) {
            log.error("Outbox relay failed; the other databases and the next tick are unaffected", e);
        }
    }

    private void cleanUp(OutboxRelay relay) {
        try {
            relay.deleteExpiredPublished(retentionDays);
        } catch (RuntimeException e) {
            log.error("Outbox cleanup failed, retrying on the next cleanup tick", e);
        }
    }

    @Override
    public synchronized void start() {
        if (executor != null) {
            return;
        }
        AtomicInteger threads = new AtomicInteger();
        // A continuously busy relay can drain for an entire tick. Reserve capacity for cleanup.
        int workers = relays.size() + (retentionDays > 0 ? 1 : 0);
        executor = Executors.newScheduledThreadPool(Math.max(1, workers), runnable -> {
            Thread thread = new Thread(runnable, "pp-messaging-outbox-relay-" + threads.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
        if (retentionDays > 0) {
            executor.scheduleWithFixedDelay(() -> relays.forEach(this::cleanUp), 0, 1, TimeUnit.MINUTES);
        }
        for (OutboxRelay relay : relays) {
            // fixed delay: one relay never overlaps with itself
            executor.scheduleWithFixedDelay(() -> drain(relay), pollInterval.toMillis(), pollInterval.toMillis(), TimeUnit.MILLISECONDS);
        }
    }

    @Override
    public synchronized void stop() {
        if (executor == null) {
            return;
        }
        executor.shutdown();
        try {
            if (!executor.awaitTermination(15, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            executor.shutdownNow();
        }
        executor = null;
    }

    @Override
    public boolean isRunning() {
        return executor != null;
    }
}
