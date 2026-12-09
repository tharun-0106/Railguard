package io.railguard.sim.engine;

import io.railguard.sim.time.VirtualClock;
import java.util.Objects;

/**
 * Single-threaded discrete-event loop. Events fire in {@link EventQueue} order and the
 * {@link VirtualClock} jumps to each event's time before its action runs. Actions may schedule
 * further events, never in the past.
 */
public final class Simulation {

    private final VirtualClock clock;
    private final EventQueue queue = new EventQueue();
    private long processed;

    public Simulation(VirtualClock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public VirtualClock clock() {
        return clock;
    }

    public long now() {
        return clock.nowMillis();
    }

    /**
     * Schedules {@code action} at {@code timeMillis}.
     *
     * @throws IllegalArgumentException if {@code timeMillis} is before the current time
     */
    public void schedule(long timeMillis, Runnable action) {
        Objects.requireNonNull(action, "action");
        if (timeMillis < clock.nowMillis()) {
            throw new IllegalArgumentException(
                    "cannot schedule in the past: now=" + clock.nowMillis() + ", at=" + timeMillis);
        }
        queue.add(timeMillis, action);
    }

    /** Schedules {@code action} {@code delayMillis} from now. */
    public void scheduleAfter(long delayMillis, Runnable action) {
        if (delayMillis < 0) {
            throw new IllegalArgumentException("delay must be non-negative: " + delayMillis);
        }
        schedule(Math.addExact(clock.nowMillis(), delayMillis), action);
    }

    /**
     * Fires every event due at or before {@code endMillis}, then moves the clock to {@code endMillis}.
     * Events after it stay queued.
     */
    public void runUntil(long endMillis) {
        while (queue.peekTime() <= endMillis) {
            EventQueue.Event event = queue.poll();
            clock.advanceTo(event.timeMillis());
            event.action().run();
            processed++;
        }
        clock.advanceTo(endMillis);
    }

    /** Events fired so far. */
    public long processedEvents() {
        return processed;
    }

    /** Events still queued. */
    public int pendingEvents() {
        return queue.size();
    }
}
