package io.railguard.core.routing;

import io.railguard.core.payment.PaymentContext;
import io.railguard.core.payment.PaymentMethod;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.SplittableRandom;

/**
 * Baseline: ε-greedy on the observed success rate per (PSP, method) over a sliding time window.
 * Outcomes are counted in fixed time buckets; the window is the last {@code windowBuckets} buckets.
 * The score is the smoothed rate {@code (s + 1) / (n + 2)}. With probability ε the PSP is chosen
 * uniformly, otherwise the best score wins (ties to the PSP listed first), so the propensity is exact:
 * {@code (1 − ε) + ε / K} for the best PSP and {@code ε / K} for the others. Restricted to some PSPs,
 * the same rule runs over the K eligible ones.
 */
public final class SlidingWindowSuccessRate implements RoutingPolicy {

    public static final String NAME = "swsr";

    private final List<String> psps;
    private final Map<String, Integer> pspIndex = new HashMap<>(); // lookup only
    private final int methods = PaymentMethod.values().length;
    private final long bucketMillis;
    private final int windowBuckets;
    private final double epsilon;
    private final SplittableRandom rng;
    // [psp * methods + method][slot]
    private final long[][] bucketId;
    private final int[][] successes;
    private final int[][] trials;

    /**
     * @param bucketMillis  bucket length
     * @param windowBuckets buckets in the window (window = bucketMillis × windowBuckets)
     * @param epsilon       exploration probability, in (0, 1)
     * @param rng           the policy's own seeded stream
     */
    public SlidingWindowSuccessRate(List<String> psps, long bucketMillis, int windowBuckets, double epsilon,
            SplittableRandom rng) {
        this.psps = List.copyOf(Objects.requireNonNull(psps, "psps"));
        if (this.psps.isEmpty() || new HashSet<>(this.psps).size() != this.psps.size()) {
            throw new IllegalArgumentException("psps must be non-empty without duplicates: " + psps);
        }
        if (bucketMillis <= 0 || windowBuckets <= 0) {
            throw new IllegalArgumentException("bucketMillis and windowBuckets must be positive");
        }
        if (!(epsilon > 0 && epsilon < 1)) {
            throw new IllegalArgumentException("epsilon must be in (0, 1): " + epsilon);
        }
        for (int i = 0; i < this.psps.size(); i++) {
            pspIndex.put(this.psps.get(i), i);
        }
        this.bucketMillis = bucketMillis;
        this.windowBuckets = windowBuckets;
        this.epsilon = epsilon;
        this.rng = Objects.requireNonNull(rng, "rng");
        int keys = this.psps.size() * methods;
        bucketId = new long[keys][windowBuckets];
        successes = new int[keys][windowBuckets];
        trials = new int[keys][windowBuckets];
        for (long[] ids : bucketId) {
            java.util.Arrays.fill(ids, Long.MIN_VALUE);
        }
    }

    /** Defaults: 5-minute window in 10-second buckets, ε = 0.05. */
    public static SlidingWindowSuccessRate withDefaults(List<String> psps, SplittableRandom rng) {
        return new SlidingWindowSuccessRate(psps, 10_000, 30, 0.05, rng);
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public Decision route(PaymentContext context, long nowMillis) {
        return choose(context, nowMillis, null);
    }

    @Override
    public Decision route(PaymentContext context, long nowMillis, Set<String> eligible) {
        return choose(context, nowMillis, Objects.requireNonNull(eligible, "eligible"));
    }

    /** {@code eligible} null: every PSP. */
    private Decision choose(PaymentContext context, long nowMillis, Set<String> eligible) {
        int k = psps.size();
        long current = Math.floorDiv(nowMillis, bucketMillis);
        int[] allowed = new int[k];
        int n = 0;
        for (int p = 0; p < k; p++) {
            if (eligible == null || eligible.contains(psps.get(p))) {
                allowed[n++] = p;
            }
        }
        if (n == 0) {
            throw new IllegalArgumentException("no eligible PSP among " + psps + ": " + eligible);
        }
        double[] score = new double[n];
        int best = 0;
        for (int i = 0; i < n; i++) {
            int key = allowed[i] * methods + context.method().ordinal();
            long s = 0;
            long t = 0;
            for (int slot = 0; slot < windowBuckets; slot++) {
                long id = bucketId[key][slot];
                if (id > current - windowBuckets && id <= current) {
                    s += successes[key][slot];
                    t += trials[key][slot];
                }
            }
            score[i] = (s + 1.0) / (t + 2.0);
            if (score[i] > score[best]) {
                best = i;
            }
        }
        boolean explore = rng.nextDouble() < epsilon;
        int chosen = explore ? rng.nextInt(n) : best;
        double propensity = chosen == best ? (1 - epsilon) + epsilon / n : epsilon / n;
        List<Decision.Candidate> candidates = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            candidates.add(new Decision.Candidate(psps.get(allowed[i]), score[i]));
        }
        return new Decision(NAME, candidates, psps.get(allowed[chosen]), propensity,
                explore ? "explore" : "best window rate");
    }

    @Override
    public void observe(ObservedOutcome outcome) {
        int reward = outcome.reward();
        Integer p = pspIndex.get(outcome.psp());
        if (reward < 0 || p == null) {
            return;
        }
        int key = p * methods + outcome.method().ordinal();
        long id = Math.floorDiv(outcome.timeMillis(), bucketMillis);
        int slot = (int) Math.floorMod(id, (long) windowBuckets);
        if (bucketId[key][slot] != id) {
            bucketId[key][slot] = id;
            successes[key][slot] = 0;
            trials[key][slot] = 0;
        }
        successes[key][slot] += reward;
        trials[key][slot]++;
    }
}
