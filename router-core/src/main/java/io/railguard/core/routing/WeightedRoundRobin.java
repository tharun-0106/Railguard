package io.railguard.core.routing;

import io.railguard.core.payment.PaymentContext;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.SplittableRandom;

/**
 * Baseline: fixed traffic split. Each attempt goes to PSP {@code p} with probability {@code w_p},
 * drawn from a seeded stream, so the long-run split matches the weights and the logged propensity
 * is the true probability {@code w_p} (a deterministic cycle would log propensity 1, which off-policy
 * evaluation cannot use). It learns nothing. A candidate's score is its weight. Restricted to some
 * PSPs, the weights are renormalised over the eligible ones.
 */
public final class WeightedRoundRobin implements RoutingPolicy, ActionProbabilities {

    public static final String NAME = "wrr";

    private final List<String> psps;
    private final double[] cumulative;
    private final List<Decision.Candidate> candidates;
    private final SplittableRandom rng;

    /**
     * @param psps    PSP ids
     * @param weights positive weights, same order; normalised to sum to 1
     * @param rng     the policy's own seeded stream
     */
    public WeightedRoundRobin(List<String> psps, double[] weights, SplittableRandom rng) {
        this.psps = List.copyOf(Objects.requireNonNull(psps, "psps"));
        this.rng = Objects.requireNonNull(rng, "rng");
        if (this.psps.isEmpty() || new HashSet<>(this.psps).size() != this.psps.size()) {
            throw new IllegalArgumentException("psps must be non-empty without duplicates: " + psps);
        }
        if (weights.length != this.psps.size()) {
            throw new IllegalArgumentException("one weight per PSP needed");
        }
        double sum = 0;
        for (double w : weights) {
            if (!(w > 0) || Double.isInfinite(w)) {
                throw new IllegalArgumentException("weights must be positive and finite: " + w);
            }
            sum += w;
        }
        cumulative = new double[weights.length];
        List<Decision.Candidate> c = new ArrayList<>();
        double acc = 0;
        for (int i = 0; i < weights.length; i++) {
            double share = weights[i] / sum;
            acc += share;
            cumulative[i] = acc;
            c.add(new Decision.Candidate(this.psps.get(i), share));
        }
        cumulative[weights.length - 1] = 1.0;
        candidates = List.copyOf(c);
    }

    /** Weights proportional to 1 / fee: cheaper PSPs get more traffic. */
    public static double[] inverseFeeWeights(long[] feesPaise) {
        double[] w = new double[feesPaise.length];
        for (int i = 0; i < w.length; i++) {
            if (feesPaise[i] <= 0) {
                throw new IllegalArgumentException("fees must be positive for inverse-fee weights: " + feesPaise[i]);
            }
            w[i] = 1.0 / feesPaise[i];
        }
        return w;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public Decision route(PaymentContext context, long nowMillis) {
        double u = rng.nextDouble();
        int i = 0;
        while (u >= cumulative[i]) {
            i++;
        }
        return new Decision(NAME, candidates, psps.get(i), candidates.get(i).score(), "weighted draw");
    }

    @Override
    public Decision route(PaymentContext context, long nowMillis, Set<String> eligible) {
        double total = 0;
        int n = 0;
        for (Decision.Candidate c : candidates) {
            if (eligible.contains(c.psp())) {
                total += c.score();
                n++;
            }
        }
        if (n == candidates.size()) {
            return route(context, nowMillis);
        }
        if (n == 0) {
            throw new IllegalArgumentException("no eligible PSP among " + psps + ": " + eligible);
        }
        List<Decision.Candidate> allowed = new ArrayList<>(n);
        for (Decision.Candidate c : candidates) {
            if (eligible.contains(c.psp())) {
                allowed.add(new Decision.Candidate(c.psp(), c.score() / total));
            }
        }
        double u = rng.nextDouble();
        double acc = 0;
        int i = 0;
        while (i < allowed.size() - 1 && u >= (acc += allowed.get(i).score())) {
            i++;
        }
        return new Decision(NAME, allowed, allowed.get(i).psp(), allowed.get(i).score(), "weighted draw");
    }

    /** The weights renormalised over the candidates, as {@link #route(PaymentContext, long, Set)} draws. */
    @Override
    public double[] probabilities(PaymentContext context, List<String> candidates) {
        double[] p = new double[candidates.size()];
        double total = 0;
        for (int i = 0; i < p.length; i++) {
            int k = psps.indexOf(candidates.get(i));
            if (k >= 0) {
                p[i] = this.candidates.get(k).score();
                total += p[i];
            }
        }
        if (total <= 0) {
            throw new IllegalArgumentException("no known PSP among " + candidates);
        }
        for (int i = 0; i < p.length; i++) {
            p[i] /= total;
        }
        return p;
    }

    @Override
    public void observe(ObservedOutcome outcome) {}
}
