package io.railguard.core.routing;

import io.railguard.core.payment.PaymentContext;
import java.util.Set;

/**
 * Chooses a PSP for each attempt and learns from observed outcomes only (CLAUDE.md rule 6). Every
 * decision carries the candidate scores and the propensity of the chosen PSP (rule 7). Not
 * thread-safe; time comes from the caller.
 */
public interface RoutingPolicy {

    /** Short stable name, recorded in every decision. */
    String name();

    /** Chooses the PSP for an attempt at {@code nowMillis}, among all of the policy's PSPs. */
    Decision route(PaymentContext context, long nowMillis);

    /**
     * Chooses among the {@code eligible} PSPs only (for example, those an outage detector has not
     * excluded). The decision's candidates are the eligible PSPs and its propensity is the probability
     * of the chosen PSP given that restriction. PSPs the policy does not know are ignored; at least one
     * must be known. When every PSP is eligible the decision, and the random draws behind it, are
     * exactly those of {@link #route(PaymentContext, long)}.
     *
     * @throws IllegalArgumentException if no eligible PSP is known to the policy
     */
    Decision route(PaymentContext context, long nowMillis, Set<String> eligible);

    /**
     * Learns from an observed outcome. Callers deliver each attempt's first final outcome once, plus
     * any non-final responses; policies that ignore them may.
     */
    void observe(ObservedOutcome outcome);
}
