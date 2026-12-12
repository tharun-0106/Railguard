package io.railguard.ope.log;

import io.railguard.core.outcome.Outcome;
import io.railguard.core.posterior.ResolutionSurvival.Kind;

/** What the PSP answered first: a final outcome, or an indeterminate one (pending or timeout). */
public enum ResponseKind {
    FINAL,
    PENDING,
    TIMEOUT;

    /** The kind of a PSP response. */
    public static ResponseKind of(Outcome response) {
        return switch (response) {
            case Outcome.Pending p -> PENDING;
            case Outcome.Timeout t -> TIMEOUT;
            default -> FINAL;
        };
    }

    public boolean indeterminate() {
        return this != FINAL;
    }

    /** The survival-curve kind of an indeterminate response. */
    public Kind survivalKind() {
        return switch (this) {
            case PENDING -> Kind.PENDING;
            case TIMEOUT -> Kind.TIMEOUT;
            case FINAL -> throw new IllegalStateException("a final response has no survival kind");
        };
    }
}
