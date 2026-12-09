package io.railguard.core.routing;

import io.railguard.core.payment.PaymentContext;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

/**
 * Baseline: always the first PSP of a fixed priority order (for example, cheapest fee first). It
 * learns nothing. Deterministic, so the propensity is 1. A candidate's score is its reverse rank.
 */
public final class StaticPriority implements RoutingPolicy {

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
    public void observe(ObservedOutcome outcome) {}
}
