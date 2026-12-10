package io.railguard.core.routing;

/**
 * What still-unresolved attempts say about each PSP before their outcomes arrive (DESIGN §8.2). It
 * sees the same observed outcomes as the routing policy (CLAUDE.md rule 6) and turns the attempts
 * that are still pending or timed out into fractional successes and failures that Thompson sampling
 * adds to its observed counts. Not thread-safe; calls come in time order.
 */
public interface PendingAwarePosterior {

    /** Short stable name of the variant. */
    String name();

    /** Every outcome the policy observes: PENDING/TIMEOUT responses open an attempt, final outcomes close it. */
    void observe(ObservedOutcome outcome);

    /**
     * Pseudo-counts as of {@code nowMillis}. Implementations may recompute them only at fixed time
     * boundaries; the returned object is owned by the implementation and valid until the next call.
     */
    PseudoCounts pseudoCounts(long nowMillis);
}
