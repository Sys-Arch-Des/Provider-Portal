package com.roomscanner.pp.messaging.outbox;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

/**
 * Runs a service's relays on one daemon thread: every {@code pollInterval} each relay publishes until it has nothing
 * due. A service with one database passes one relay, a sharded service one per shard. A relay that throws does not
 * stop the others, and is tried again at the next tick.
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

    /** One pass over every relay; also what the schedule runs. */
    public void runOnce() {
        for (OutboxRelay relay : relays) {
            try {
                while (relay.publishPending() > 0) {
                    // keep going while rows were sent: per-key order lets each run send one row per key
                }
            } catch (RuntimeException e) {
                log.error("Outbox relay failed; the other databases and the next tick are unaffected", e);
            }
        }
    }

    @Override
    public synchronized void start() {
        if (executor != null) {
            return;
        }
        executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "pp-messaging-outbox-relay");
            thread.setDaemon(true);
            return thread;
        });
        executor.scheduleWithFixedDelay(this::runOnce, pollInterval.toMillis(), pollInterval.toMillis(), TimeUnit.MILLISECONDS);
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
