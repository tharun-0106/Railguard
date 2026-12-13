package io.railguard.service.engine;

import io.railguard.core.time.Clock;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * The service's {@link Waker}: one timer thread counts down, and each wake-up runs on its own virtual
 * thread, so the allocator's scheduled ticks (DESIGN §12) never hold up the timer.
 */
public final class VirtualThreadWaker implements Waker, AutoCloseable {

    private final Clock clock;
    private final ScheduledExecutorService timer;
    private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();

    public VirtualThreadWaker(Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.timer = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "railguard-waker");
            t.setDaemon(true);
            return t;
        });
    }

    @Override
    public void wakeAt(long timeMillis, Runnable wake) {
        long delay = Math.max(0, timeMillis - clock.nowMillis());
        try {
            timer.schedule(() -> workers.execute(wake), delay, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException e) {
            // shutting down: nothing to wake
        }
    }

    @Override
    public void close() {
        timer.shutdownNow();
        workers.shutdownNow();
    }
}
