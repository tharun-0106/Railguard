package io.railguard.core.status;

import io.railguard.core.outcome.Outcome;
import java.util.Objects;

/** Answer of a PSP/bank status API to one status check. */
public sealed interface StatusCheckResult {

    StillPending STILL_PENDING = new StillPending();
    Unavailable UNAVAILABLE = new Unavailable();

    /** The attempt has a final outcome. */
    record Resolved(Outcome outcome) implements StatusCheckResult {
        public Resolved {
            Objects.requireNonNull(outcome, "outcome");
            if (!outcome.isFinal()) {
                throw new IllegalArgumentException("resolved outcome must be final: " + outcome.kind());
            }
        }
    }

    /** The attempt is still in flight at the bank. */
    record StillPending() implements StatusCheckResult {}

    /** The status API refused or failed the call (for example, the bank is over capacity). */
    record Unavailable() implements StatusCheckResult {}
}
