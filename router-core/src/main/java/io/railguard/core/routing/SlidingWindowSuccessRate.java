package io.railguard.core.routing;

import io.railguard.core.payment.PaymentContext;
import io.railguard.core.payment.PaymentMethod;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.SplittableRandom;

/**
 * Baseline: ε-greedy on the observed success rate per (PSP, method) over a sliding time window.
 * Outcomes are counted in fixed time buckets; the window is the last {@code windowBuckets} buckets.
 * The score is the smoothed rate {@code (s + 1) / (n + 2)}. With probability ε the PSP is chosen
 * uniformly, otherwise the best score wins (ties to the PSP listed first), so the propensity is exact:
 * {@code (1 − ε) + ε / K} for the best PSP and {@code ε / K} for the others.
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
        int k = psps.size();
        long current = Math.floorDiv(nowMillis, bucketMillis);
        double[] score = new double[k];
        int best = 0;
        for (int p = 0; p < k; p++) {
            int key = p * methods + context.method().ordinal();
            long s = 0;
            long n = 0;
            for (int slot = 0; slot < windowBuckets; slot++) {
                long id = bucketId[key][slot];
                if (id > current - windowBuckets && id <= current) {
                    s += successes[key][slot];
                    n += trials[key][slot];
                }
            }
            score[p] = (s + 1.0) / (n + 2.0);
            if (score[p] > score[best]) {
                best = p;
            }
        }
        boolean explore = rng.nextDouble() < epsilon;
        int chosen = explore ? rng.nextInt(k) : best;
        double propensity = chosen == best ? (1 - epsilon) + epsilon / k : epsilon / k;
        List<Decision.Candidate> candidates = new ArrayList<>(k);
        for (int p = 0; p < k; p++) {
            candidates.add(new Decision.Candidate(psps.get(p), score[p]));
        }
        return new Decision(NAME, candidates, psps.get(chosen), propensity, explore ? "explore" : "best window rate");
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
