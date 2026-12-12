package io.railguard.ope.estimate;

import io.railguard.core.payment.PaymentMethod;
import io.railguard.ope.censoring.CensoringWeights;
import io.railguard.ope.log.LogRecord;
import io.railguard.ope.log.LoggedRow;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * One evaluation problem: a log snapshot's rows for one window, a target policy and the censoring
 * weights, prepared once so that every estimator reads the same numbers. Per row it holds the
 * importance weight π(aᵢ|xᵢ) / μᵢ, the target's distribution over the row's candidates, the observed
 * reward or q(a), and the observe probability. Outcome models are fitted lazily, once per treatment.
 */
public final class EvaluationSet {

    final int n;
    final int observedCount;
    final boolean[] observed;
    final double[] reward;
    /** Observe probability of an observed row; NaN for a pending one. */
    final double[] observeProbability;
    /** q(a) of a pending row; NaN for an observed one. */
    final double[] eventualSuccess;
    final double[] weight;
    /** Target probabilities over the row's candidates, or null rows (on-policy). */
    final double[][] targetProbabilities;
    final int[][] candidatePsp;
    final int[] chosen;
    final int[] method;
    final int[] bank;
    final int psps;
    final int banks;
    private final OutcomeModel[] models = new OutcomeModel[CensoringTreatment.values().length];

    private EvaluationSet(List<LoggedRow> rows, TargetPolicy target, CensoringWeights weights) {
        n = rows.size();
        observed = new boolean[n];
        reward = new double[n];
        observeProbability = new double[n];
        eventualSuccess = new double[n];
        weight = new double[n];
        targetProbabilities = new double[n][];
        candidatePsp = new int[n][];
        chosen = new int[n];
        method = new int[n];
        bank = new int[n];
        Map<String, Integer> pspIndex = new HashMap<>();
        Map<String, Integer> bankIndex = new HashMap<>();
        int obs = 0;
        for (int i = 0; i < n; i++) {
            LoggedRow row = rows.get(i);
            LogRecord r = row.record();
            List<String> c = r.candidates();
            candidatePsp[i] = new int[c.size()];
            for (int k = 0; k < c.size(); k++) {
                candidatePsp[i][k] = pspIndex.computeIfAbsent(c.get(k), key -> pspIndex.size());
            }
            chosen[i] = r.chosenIndex();
            method[i] = r.context().method().ordinal();
            bank[i] = bankIndex.computeIfAbsent(r.context().bank(), key -> bankIndex.size());
            double[] pi = target.probabilities(r);
            if (pi != null && pi.length != c.size()) {
                throw new IllegalArgumentException("target " + target.name() + " gave " + pi.length
                        + " probabilities for " + c.size() + " candidates");
            }
            targetProbabilities[i] = pi;
            weight[i] = pi == null ? 1.0 : pi[chosen[i]] / r.propensity();
            observed[i] = row.observed();
            if (observed[i]) {
                obs++;
                reward[i] = row.reward();
                observeProbability[i] = positive(weights.observeProbability(row), "observe probability");
                eventualSuccess[i] = Double.NaN;
            } else {
                observeProbability[i] = Double.NaN;
                eventualSuccess[i] = unit(weights.eventualSuccess(row), "q(a)");
            }
        }
        observedCount = obs;
        psps = pspIndex.size();
        banks = bankIndex.size();
    }

    /** Prepares one evaluation; reads every row's target probabilities and censoring weights once. */
    public static EvaluationSet of(List<LoggedRow> rows, TargetPolicy target, CensoringWeights weights) {
        Objects.requireNonNull(rows, "rows");
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(weights, "weights");
        return new EvaluationSet(rows, target, weights);
    }

    /** Rows in the snapshot window. */
    public int size() {
        return n;
    }

    /** Rows whose outcome was known at the snapshot. */
    public int observedCount() {
        return observedCount;
    }

    /** Share of rows pending at cutoff; NaN when empty. */
    public double pendingShare() {
        return n == 0 ? Double.NaN : (double) (n - observedCount) / n;
    }

    /** Whether row {@code i} enters an estimate under {@code t}: DROP keeps observed rows only. */
    boolean included(int i, CensoringTreatment t) {
        return t != CensoringTreatment.DROP || observed[i];
    }

    /** Number of rows {@code t} keeps. */
    int count(CensoringTreatment t) {
        return t == CensoringTreatment.DROP ? observedCount : n;
    }

    /** Row {@code i}'s outcome under {@code t}: the reward if observed, else 0 (as failure) or q(a) (aware). */
    double outcome(int i, CensoringTreatment t) {
        if (observed[i]) {
            return reward[i];
        }
        return switch (t) {
            case DROP -> throw new IllegalStateException("a dropped row has no outcome");
            case AS_FAILURE -> 0.0;
            case AWARE -> eventualSuccess[i];
        };
    }

    /** The outcome model fitted under {@code t}, cached. */
    OutcomeModel model(CensoringTreatment t) {
        OutcomeModel m = models[t.ordinal()];
        if (m == null) {
            m = OutcomeModel.fit(this, t);
            models[t.ordinal()] = m;
        }
        return m;
    }

    /** Σₐ π(a|xᵢ) m̂(a, xᵢ), or m̂(aᵢ, xᵢ) on-policy. */
    double directValue(int i, OutcomeModel m) {
        double[] pi = targetProbabilities[i];
        if (pi == null) {
            return m.predict(candidatePsp[i][chosen[i]], method[i], bank[i]);
        }
        double v = 0;
        for (int k = 0; k < pi.length; k++) {
            if (pi[k] > 0) {
                v += pi[k] * m.predict(candidatePsp[i][k], method[i], bank[i]);
            }
        }
        return v;
    }

    /** m̂(aᵢ, xᵢ) for the chosen PSP. */
    double chosenPrediction(int i, OutcomeModel m) {
        return m.predict(candidatePsp[i][chosen[i]], method[i], bank[i]);
    }

    static int methods() {
        return PaymentMethod.values().length;
    }

    private static double positive(double v, String what) {
        if (!(v > 0 && v <= 1)) {
            throw new IllegalArgumentException(what + " must be in (0, 1]: " + v);
        }
        return v;
    }

    private static double unit(double v, String what) {
        if (!(v >= 0 && v <= 1)) {
            throw new IllegalArgumentException(what + " must be in [0, 1]: " + v);
        }
        return v;
    }
}
