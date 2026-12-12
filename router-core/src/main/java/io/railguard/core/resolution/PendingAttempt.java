package io.railguard.core.resolution;

import io.railguard.core.payment.PaymentMethod;
import io.railguard.core.posterior.ResolutionSurvival.Kind;
import java.util.Objects;

/**
 * An attempt whose outcome is not yet known (pending or timed out), as the router sees it.
 *
 * @param method      the payment method (with the bank, the attempt's segment)
 * @param kind        whether the PSP answered pending or timed out
 * @param createdAt   when the attempt was sent to the PSP (status-check limits count from here)
 * @param respondedAt when the PSP answered pending, or when the router gave up waiting (timeout)
 */
public record PendingAttempt(long attemptId, long intentId, String psp, String bank, PaymentMethod method, Kind kind,
        long createdAt, long respondedAt) {
    public PendingAttempt {
        Objects.requireNonNull(psp, "psp");
        Objects.requireNonNull(bank, "bank");
        Objects.requireNonNull(method, "method");
        Objects.requireNonNull(kind, "kind");
        if (respondedAt < createdAt) {
            throw new IllegalArgumentException("respondedAt before createdAt");
        }
    }
}
