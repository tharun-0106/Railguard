package io.railguard.core.routing;

import io.railguard.core.outcome.Outcome;
import io.railguard.core.payment.PaymentMethod;
import java.util.Objects;

/**
 * An outcome the router has observed for one attempt: a PSP response, a webhook or a status-check
 * answer. This is all a policy learns from (CLAUDE.md rule 6); it never carries simulator ground truth.
 *
 * @param timeMillis when the router learned it
 * @param source     how it was learned
 * @param outcome    the observed outcome; {@link Outcome#PENDING} or {@link Outcome#TIMEOUT} if not yet final
 */
public record ObservedOutcome(
        long timeMillis, Source source, long attemptId, long intentId, String psp, String bank, PaymentMethod method,
        Outcome outcome) {

    public enum Source {
        RESPONSE,
        WEBHOOK,
        STATUS_CHECK
    }

    public ObservedOutcome {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(psp, "psp");
        Objects.requireNonNull(bank, "bank");
        Objects.requireNonNull(method, "method");
        Objects.requireNonNull(outcome, "outcome");
    }

    /**
     * Learning signal for PSP-quality estimates: 1 for a success, 0 for a technical decline, -1 when
     * the outcome says nothing about the PSP. Business declines are the customer's or the bank's
     * decision and do not depend on the PSP; pending and timeout are not outcomes yet.
     */
    public int reward() {
        return switch (outcome) {
            case Outcome.Success s -> 1;
            case Outcome.TechnicalDecline d -> 0;
            case Outcome.BusinessDecline d -> -1;
            case Outcome.Pending p -> -1;
            case Outcome.Timeout t -> -1;
        };
    }
}
