package io.railguard.core.resolution;

import java.util.Objects;

/**
 * An open attempt the gate would let the router check now, with its check history.
 *
 * @param checksSent  checks sent for it so far
 * @param lastCheckAt when the last one was sent, or {@link #NEVER}
 * @param checksLeft  checks the per-attempt cap still allows in the current sliding window (≥ 1)
 */
public record CheckCandidate(PendingAttempt attempt, int checksSent, long lastCheckAt, int checksLeft) {

    public static final long NEVER = Long.MIN_VALUE;

    public CheckCandidate {
        Objects.requireNonNull(attempt, "attempt");
        if (checksSent < 0 || checksLeft <= 0) {
            throw new IllegalArgumentException("checksSent must be >= 0 and checksLeft > 0");
        }
        if ((checksSent == 0) != (lastCheckAt == NEVER)) {
            throw new IllegalArgumentException("lastCheckAt must be NEVER exactly when no check was sent");
        }
    }
}
