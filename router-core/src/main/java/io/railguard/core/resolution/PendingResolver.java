package io.railguard.core.resolution;

import io.railguard.core.outcome.Outcome;

/**
 * Decides when to spend status checks on indeterminate attempts. A resolver asks the
 * {@link io.railguard.core.status.StatusCheckGate} for every check; it never calls a status API itself.
 * Not thread-safe; time comes from the caller.
 */
public interface PendingResolver {

    /** Short stable name for reports. */
    String name();

    /** The router routed a new intent at {@code nowMillis} (a budgeted resolver earns check credit per intent). */
    default void onRouted(long nowMillis) {}

    /** An attempt answered pending or timed out at {@code nowMillis}. */
    void onIndeterminate(PendingAttempt attempt, long nowMillis);

    /**
     * The attempt's final outcome is known (webhook or status check); no more checks for it. Delivered
     * in the same event as the observation, after the routing policy and the outage detectors.
     */
    void onResolved(long attemptId, Outcome outcome, long nowMillis);
}
