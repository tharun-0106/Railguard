package io.railguard.sim.time;

import io.railguard.core.time.Clock;

/**
 * Simulated time, advanced explicitly by the discrete-event engine.
 *
 * <p>Time is monotonic: any attempt to move it backwards throws, so an event scheduled in the past
 * is a bug that surfaces immediately rather than a silently reordered run. Not thread-safe; a
 * simulation run is single-threaded.
 */
public final class VirtualClock implements Clock {

    private long nowMillis;

    /** Creates a clock that starts at {@code startMillis} (epoch milliseconds). */
    public VirtualClock(long startMillis) {
        this.nowMillis = startMillis;
    }

    @Override
    public long nowMillis() {
        return nowMillis;
    }

    /**
     * Moves time to {@code targetMillis}. Staying at the current time is allowed.
     *
     * @throws IllegalArgumentException if {@code targetMillis} is before the current time
     */
    public void advanceTo(long targetMillis) {
        if (targetMillis < nowMillis) {
            throw new IllegalArgumentException(
                    "virtual time cannot go backwards: now=" + nowMillis + ", target=" + targetMillis);
        }
        nowMillis = targetMillis;
    }

    /**
     * Moves time forward by {@code deltaMillis}.
     *
     * @throws IllegalArgumentException if {@code deltaMillis} is negative
     * @throws ArithmeticException if the result overflows
     */
    public void advanceBy(long deltaMillis) {
        if (deltaMillis < 0) {
            throw new IllegalArgumentException("delta must be non-negative: " + deltaMillis);
        }
        nowMillis = Math.addExact(nowMillis, deltaMillis);
    }

    @Override
    public String toString() {
        return "VirtualClock[" + now() + "]";
    }
}
