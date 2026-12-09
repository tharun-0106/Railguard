package io.railguard.core.resolution;

import java.util.Objects;

/**
 * An attempt whose outcome is not yet known (pending or timed out), as the router sees it.
 *
 * @param createdAt   when the attempt was sent to the PSP (status-check limits count from here)
 * @param respondedAt when the PSP answered pending, or when the router gave up waiting (timeout)
 */
public record PendingAttempt(long attemptId, long intentId, String psp, String bank, long createdAt, long respondedAt) {
    public PendingAttempt {
        Objects.requireNonNull(psp, "psp");
        Objects.requireNonNull(bank, "bank");
        if (respondedAt < createdAt) {
            throw new IllegalArgumentException("respondedAt before createdAt");
        }
    }
}
