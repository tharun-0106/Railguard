package io.railguard.service.time;

import io.railguard.core.time.Clock;

/**
 * Wall-clock time for the live service. The only {@link Clock} that reads the system time;
 * simulation and experiments use the simulator's virtual clock instead.
 */
public final class SystemClock implements Clock {

    @Override
    public long nowMillis() {
        return System.currentTimeMillis();
    }
}
