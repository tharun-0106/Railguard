package io.railguard.core.resolution;

/**
 * Decides when to spend status checks on indeterminate attempts. A resolver asks the
 * {@link io.railguard.core.status.StatusCheckGate} for every check; it never calls a status API itself.
 * Not thread-safe; time comes from the caller.
 */
public interface PendingResolver {

    /** Short stable name for reports. */
    String name();

    /** An attempt answered pending or timed out at {@code nowMillis}. */
    void onIndeterminate(PendingAttempt attempt, long nowMillis);

    /** The attempt's final outcome is known (webhook or status check); no more checks for it. */
    void onResolved(long attemptId, long nowMillis);
}
