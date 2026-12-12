package io.railguard.ope.log;

import io.railguard.core.posterior.ResolutionSurvival.Kind;

/** A logged row's outcome as a log snapshot shows it. */
public sealed interface Censoring {

    /** The final outcome was known at the snapshot: reward 1 for a success, 0 otherwise. */
    record Observed(int reward) implements Censoring {
        public Observed {
            if (reward != 0 && reward != 1) {
                throw new IllegalArgumentException("reward must be 0 or 1: " + reward);
            }
        }
    }

    /**
     * Still unresolved at the snapshot ("pending at cutoff").
     *
     * @param kind      pending or timeout
     * @param ageMillis time from the indeterminate response to the snapshot
     */
    record PendingAtCutoff(Kind kind, long ageMillis) implements Censoring {
        public PendingAtCutoff {
            if (ageMillis < 0) {
                throw new IllegalArgumentException("age must be non-negative: " + ageMillis);
            }
        }
    }
}
