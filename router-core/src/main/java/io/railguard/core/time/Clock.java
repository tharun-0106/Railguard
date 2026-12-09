package io.railguard.core.time;

import java.time.Instant;

/**
 * Source of "now" for everything in router-core.
 *
 * <p>Router code never reads wall-clock time directly: in simulation it is driven by the simulator's
 * virtual clock so runs are deterministic, and in the live service by the system clock.
 */
@FunctionalInterface
public interface Clock {

    /** Current time in milliseconds since the Unix epoch. */
    long nowMillis();

    /** Current time as an {@link Instant}; always consistent with {@link #nowMillis()}. */
    default Instant now() {
        return Instant.ofEpochMilli(nowMillis());
    }
}
