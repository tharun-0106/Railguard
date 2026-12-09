package io.railguard.core.routing;

import io.railguard.core.payment.PaymentContext;

/**
 * Chooses a PSP for each attempt and learns from observed outcomes only (CLAUDE.md rule 6). Every
 * decision carries the candidate scores and the propensity of the chosen PSP (rule 7). Not
 * thread-safe; time comes from the caller.
 */
public interface RoutingPolicy {

    /** Short stable name, recorded in every decision. */
    String name();

    /** Chooses the PSP for an attempt at {@code nowMillis}. */
    Decision route(PaymentContext context, long nowMillis);

    /**
     * Learns from an observed outcome. Callers deliver each attempt's first final outcome once, plus
     * any non-final responses; policies that ignore them may.
     */
    void observe(ObservedOutcome outcome);
}
