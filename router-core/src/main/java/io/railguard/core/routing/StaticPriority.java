package io.railguard.core.routing;

import io.railguard.core.payment.PaymentContext;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Baseline: always the first PSP of a fixed priority order (for example, cheapest fee first). It
 * learns nothing. Deterministic, so the propensity is 1. A candidate's score is its reverse rank.
 * Restricted to some PSPs, it takes the first eligible one in the same order.
 */
public final class StaticPriority implements RoutingPolicy, ActionProbabilities {

    public static final String NAME = "static";

    private final List<String> order;
    private final List<Decision.Candidate> candidates;

    /** @param order PSP ids, highest priority first */
    public StaticPriority(List<String> order) {
        this.order = List.copyOf(Objects.requireNonNull(order, "order"));
        if (this.order.isEmpty() || new HashSet<>(this.order).size() != this.order.size()) {
            throw new IllegalArgumentException("order must be non-empty without duplicates: " + order);
        }
        List<Decision.Candidate> c = new ArrayList<>();
        for (int i = 0; i < this.order.size(); i++) {
            c.add(new Decision.Candidate(this.order.get(i), this.order.size() - i));
        }
        candidates = List.copyOf(c);
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public Decision route(PaymentContext context, long nowMillis) {
        return new Decision(NAME, candidates, order.getFirst(), 1.0, "priority 1");
    }

    @Override
    public Decision route(PaymentContext context, long nowMillis, Set<String> eligible) {
        List<Decision.Candidate> allowed = new ArrayList<>(candidates.size());
        for (Decision.Candidate c : candidates) {
            if (eligible.contains(c.psp())) {
                allowed.add(c);
            }
        }
        if (allowed.size() == candidates.size()) {
            return route(context, nowMillis);
        }
        if (allowed.isEmpty()) {
            throw new IllegalArgumentException("no eligible PSP among " + order + ": " + eligible);
        }
        int rank = order.indexOf(allowed.getFirst().psp()) + 1;
        return new Decision(NAME, allowed, allowed.getFirst().psp(), 1.0, "priority " + rank);
    }

    /** One-hot on the highest-priority candidate, as {@link #route(PaymentContext, long, Set)} picks. */
    @Override
    public double[] probabilities(PaymentContext context, List<String> candidates) {
        double[] p = new double[candidates.size()];
        int best = -1;
        int bestRank = Integer.MAX_VALUE;
        for (int i = 0; i < p.length; i++) {
            int rank = order.indexOf(candidates.get(i));
            if (rank >= 0 && rank < bestRank) {
                best = i;
                bestRank = rank;
            }
        }
        if (best < 0) {
            throw new IllegalArgumentException("no known PSP among " + candidates);
        }
        p[best] = 1.0;
        return p;
    }

    @Override
    public void observe(ObservedOutcome outcome) {}
}
