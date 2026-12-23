package com.roomscanner.pp.booking.quote;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

class QuoteConfigurationTest {

    private static GenericApplicationContext contextWithThePool() {
        var context = new GenericApplicationContext();
        context.registerBean(ThreadPoolTaskExecutor.class, () -> new QuoteConfiguration().quotePool());
        context.refresh();
        return context;
    }

    @Test
    void aQuoteAboveTheLimitIsRefusedAtOnceInsteadOfWaiting() {
        var release = new CountDownLatch(1);
        try (var context = contextWithThePool()) {
            var pool = context.getBean(ThreadPoolTaskExecutor.class);
            try {
                for (int i = 0; i < QuoteConfiguration.MAX_RUNNING_QUOTES; i++) {
                    pool.execute(() -> await(release));
                }
                assertThatThrownBy(() -> pool.execute(() -> {})).isInstanceOf(RejectedExecutionException.class);
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void aRunningQuoteEndsNormallyBeforeTheContextIsClosed() throws Exception {
        var started = new CountDownLatch(1);
        var end = new AtomicReference<String>();
        var context = contextWithThePool();
        context.getBean(ThreadPoolTaskExecutor.class).execute(() -> {
            started.countDown();
            try {
                Thread.sleep(500);
                end.set("finished");
            } catch (InterruptedException e) {
                end.set("interrupted");
            }
        });
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();

        context.close();

        assertThat(end.get()).isEqualTo("finished");
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
