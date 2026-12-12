package io.railguard.core.resolution;

import io.railguard.core.outcome.Outcome;
import java.util.List;

/**
 * Chooses which pending payments are worth a status check (DESIGN §8.4) by scoring them; the caller
 * checks the highest scores first, through the {@link io.railguard.core.status.StatusCheckGate},
 * which decides whether each check is allowed. An allocator never calls a status API or the gate.
 * Not thread-safe; calls come in time order.
 */
public interface CheckAllocator {

    /** Short stable name for reports. */
    String name();

    /** An attempt became indeterminate at {@code nowMillis}. */
    void opened(PendingAttempt attempt, long nowMillis);

    /** The router learned the attempt's final outcome at {@code nowMillis}. */
    void resolved(long attemptId, Outcome outcome, long nowMillis);

    /** Writes a score per candidate into {@code scores} (same order); higher is checked first. */
    void score(List<CheckCandidate> candidates, long nowMillis, double[] scores);
}
