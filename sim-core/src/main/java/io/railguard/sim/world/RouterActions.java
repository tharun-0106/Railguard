package io.railguard.sim.world;

import java.util.function.Consumer;

/** What a {@link SimRouter} may do in the world. Every action takes effect at the current simulated time or later. */
public interface RouterActions {

    /** Current simulated time. */
    long now();

    /**
     * Starts the next attempt of an intent now (after the current event): the world calls
     * {@link SimRouter#route} again with the intent's context and sends the attempt where it says.
     */
    void retry(long intentId);

    /**
     * Calls the status API for an indeterminate attempt now (after the current event). The answer
     * arrives as an {@link Observation} with source {@link Observation.Source#STATUS_CHECK}.
     *
     * @param customerInitiated the user asked for the status (counts toward the per-attempt cap,
     *                          exempt from the peak-hour cap)
     */
    void statusCheck(long attemptId, boolean customerInitiated);

    /** Runs {@code action} at {@code timeMillis}, which must not be in the past. */
    void at(long timeMillis, Consumer<RouterActions> action);
}
