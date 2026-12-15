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
    private volatile ScheduledExecutorService executor;

    public OutboxRelayScheduler(List<OutboxRelay> relays, Duration pollInterval) {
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

    @Override
    public synchronized void start() {
        if (executor != null) {
            return;
        }
        AtomicInteger threads = new AtomicInteger();
        executor = Executors.newScheduledThreadPool(Math.max(1, relays.size()), runnable -> {
            Thread thread = new Thread(runnable, "pp-messaging-outbox-relay-" + threads.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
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
