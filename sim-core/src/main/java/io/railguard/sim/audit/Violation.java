package io.railguard.sim.audit;

import java.util.Objects;

/**
 * One broken invariant.
 *
 * @param invariant  which invariant
 * @param timeMillis simulated time of the offending event
 * @param intentId   payment intent, or 0 if none
 * @param attemptId  attempt, or 0 if none
 * @param reason     one line saying what happened
 */
public record Violation(Invariant invariant, long timeMillis, long intentId, long attemptId, String reason) {

    public Violation {
        Objects.requireNonNull(invariant, "invariant");
        Objects.requireNonNull(reason, "reason");
    }
}
