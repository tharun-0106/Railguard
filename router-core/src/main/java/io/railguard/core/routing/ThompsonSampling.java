package io.railguard.core.routing;

import io.railguard.core.payment.PaymentContext;
import io.railguard.core.payment.PaymentMethod;
import io.railguard.core.stats.ArgmaxPropensity;
import io.railguard.core.stats.BetaSampler;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.SplittableRandom;

/**
 * Baseline Thompson sampling (DESIGN §8.1): a Beta posterior per (PSP, segment), with hierarchical
 * fallback and exponential decay. It learns from resolved outcomes: pending and timed-out attempts
 * count once a webhook or status check resolves them, unless a pending-aware posterior is given (below).
 *
 * <p><b>Hierarchy.</b> Three levels per PSP: PSP → (PSP, method) → (PSP, method, bank). The PSP level
 * has a Beta(1, 1) prior; each lower level uses its parent's posterior mean {@code μ} as a prior worth
 * {@code priorStrength} pseudo-observations: Beta(m·μ + s, m·(1 − μ) + f). A segment with little data
 * falls back to its parent. Counts decay with {@code halfLifeMillis}.
 *
 * <p><b>Exploration floor and propensity.</b> With probability γ the PSP is drawn uniformly; otherwise
 * it is the argmax of one posterior draw per PSP. The logged propensity is
 * {@code (1 − γ)·P̂(chosen is argmax) + γ / K}, never below {@code γ / K}, where P̂ is the Monte Carlo
 * estimate of {@link ArgmaxPropensity} from {@code propensitySamples} draws per PSP taken from a
 * separate stream, so the estimate's accuracy never changes which PSP is chosen. Candidate scores are
 * the posterior draws that decided.
 *
 * <p><b>Pending-aware variants</b> (DESIGN §8.2). Given a {@link PendingAwarePosterior}, its
 * pseudo-counts for still-unresolved attempts are added to the observed counts at every level before
 * sampling, so decisions, candidate scores and propensities all use the adjusted posterior. Without
 * one, the arithmetic is exactly that of the baseline.
 *
 * <p><b>Restricted routing.</b> Restricted to some PSPs, the same rule runs over the K eligible ones:
 * argmax of their draws, uniform exploration among them, propensity from their draws only. Every PSP
 * is still drawn, so the random streams advance the same way whatever the restriction.
 *
 * <p><b>Feedback-cost-aware variant</b> (DESIGN §8.3). Given a {@link CheckCostEstimator} and κ > 0,
 * PSP p's score is {@code θ̃ₚ − κ · ĉₚ}, with ĉₚ the estimated status checks per payment on p for the
 * payment's bank. The same penalty is subtracted from the Monte Carlo draws, so the propensity is that
 * of the penalised argmax, and the candidate scores are the penalised draws. This policy feeds the
 * estimator the outcomes it observes; whoever sends status checks reports them to the estimator. With
 * κ = 0 or no estimator, the arithmetic is exactly that of the baseline. The posterior itself
 * ({@link SegmentPosterior}) is never penalised.
 */
public final class ThompsonSampling implements RoutingPolicy, SegmentPosterior {

    public static final String NAME = "ts";

    /**
     * @param halfLifeMillis    decay half-life of observed counts
     * @param priorStrength     pseudo-observations a parent's mean is worth as a child's prior
     * @param explore           γ, probability of a uniform choice; the propensity floor is γ / K
     * @param propensitySamples Monte Carlo draws per PSP for the propensity estimate
     */
    public record Config(double halfLifeMillis, double priorStrength, double explore, int propensitySamples) {
        public Config {
            if (!(halfLifeMillis > 0) || Double.isInfinite(halfLifeMillis)) {
                throw new IllegalArgumentException("halfLifeMillis must be positive: " + halfLifeMillis);
            }
            if (!(priorStrength > 0) || Double.isInfinite(priorStrength)) {
                throw new IllegalArgumentException("priorStrength must be positive: " + priorStrength);
            }
            if (!(explore > 0 && explore < 1)) {
                throw new IllegalArgumentException("explore must be in (0, 1): " + explore);
            }
            if (propensitySamples <= 0) {
                throw new IllegalArgumentException("propensitySamples must be positive: " + propensitySamples);
            }
        }

        /** Fixed before any experiment, not tuned: 15-min half-life, prior worth 10, γ = 0.02, 32 draws per PSP. */
        public static Config defaults() {
            return new Config(15 * 60_000.0, 10, 0.02, 32);
        }
    }

    private static final int METHODS = PaymentMethod.values().length;

    private final List<String> psps;
    private final List<String> banks;
    private final Map<String, Integer> pspIndex = new HashMap<>(); // lookup only
    private final Map<String, Integer> bankIndex = new HashMap<>(); // lookup only
    private final Config config;
    private final String name;
    private final PendingAwarePosterior pending; // null: standard Thompson sampling
    private final CheckCostEstimator cost; // null: no feedback-cost term
    private final double kappa;
    private final ObservedStats pspStats;
    private final ObservedStats methodStats;
    private final ObservedStats bankStats;
    private final BetaSampler decisionDraws;
    private final SplittableRandom exploreRng;
    private final BetaSampler propensityDraws;
    // per-decision buffers, reused (a policy is single-threaded)
    private final double[] alpha;
    private final double[] beta;
    private final double[][] draws;

    /**
     * @param psps          PSP ids
     * @param banks         payer bank ids (segments); unknown banks fall back to the (PSP, method) level
     * @param decisionRng   stream for the posterior draws that decide
     * @param exploreRng    stream for the γ-exploration coin and uniform choice
     * @param propensityRng stream for the Monte Carlo propensity estimate
     */
    public ThompsonSampling(List<String> psps, List<String> banks, Config config, SplittableRandom decisionRng,
            SplittableRandom exploreRng, SplittableRandom propensityRng) {
        this(psps, banks, config, NAME, null, decisionRng, exploreRng, propensityRng);
    }

    /**
     * A pending-aware variant: {@code pending} must have been built with the same PSP and bank lists.
     *
     * @param name    the policy name recorded in every decision
     * @param pending pseudo-counts for unresolved attempts; null for standard Thompson sampling
     */
    public ThompsonSampling(List<String> psps, List<String> banks, Config config, String name,
            PendingAwarePosterior pending, SplittableRandom decisionRng, SplittableRandom exploreRng,
            SplittableRandom propensityRng) {
        this(psps, banks, config, name, pending, null, 0, decisionRng, exploreRng, propensityRng);
    }

    /**
     * A feedback-cost-aware variant (DESIGN §8.3): {@code cost} must have been built with the same PSP
     * and bank lists.
     *
     * @param cost  status-check cost per payment; null for no feedback-cost term
     * @param kappa κ ≥ 0, success probability given up per expected status check
     */
    public ThompsonSampling(List<String> psps, List<String> banks, Config config, String name,
            PendingAwarePosterior pending, CheckCostEstimator cost, double kappa, SplittableRandom decisionRng,
            SplittableRandom exploreRng, SplittableRandom propensityRng) {
        this.name = Objects.requireNonNull(name, "name");
        this.pending = pending;
        if (!(kappa >= 0) || Double.isInfinite(kappa)) {
            throw new IllegalArgumentException("kappa must be non-negative and finite: " + kappa);
        }
        this.kappa = kappa;
        this.cost = kappa > 0 ? Objects.requireNonNull(cost, "cost (kappa > 0)") : cost;
        if (cost != null && (!cost.psps().equals(List.copyOf(psps)) || !cost.banks().equals(List.copyOf(banks)))) {
            throw new IllegalArgumentException("the cost estimator must use the same PSPs and banks");
        }
        this.psps = List.copyOf(Objects.requireNonNull(psps, "psps"));
        this.banks = List.copyOf(Objects.requireNonNull(banks, "banks"));
        if (this.psps.isEmpty() || new HashSet<>(this.psps).size() != this.psps.size()) {
            throw new IllegalArgumentException("psps must be non-empty without duplicates: " + psps);
        }
        if (new HashSet<>(this.banks).size() != this.banks.size()) {
            throw new IllegalArgumentException("banks must not repeat: " + banks);
        }
        for (int i = 0; i < this.psps.size(); i++) {
            pspIndex.put(this.psps.get(i), i);
        }
        for (int i = 0; i < this.banks.size(); i++) {
            bankIndex.put(this.banks.get(i), i);
        }
        this.config = Objects.requireNonNull(config, "config");
        int k = this.psps.size();
        pspStats = new ObservedStats(k, config.halfLifeMillis());
        methodStats = new ObservedStats(k * METHODS, config.halfLifeMillis());
        bankStats = new ObservedStats(Math.max(1, k * METHODS * this.banks.size()), config.halfLifeMillis());
        decisionDraws = new BetaSampler(decisionRng);
        this.exploreRng = Objects.requireNonNull(exploreRng, "exploreRng");
        propensityDraws = new BetaSampler(propensityRng);
        alpha = new double[k];
        beta = new double[k];
        draws = new double[k][config.propensitySamples()];
    }

    @Override
    public String name() {
        return name;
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
        int m = context.method().ordinal();
        Integer b = bankIndex.get(context.bank());
        for (int p = 0; p < k; p++) {
            posterior(p, m, b, nowMillis, alpha, beta);
        }

        double[] penalty = null;
        if (cost != null && kappa > 0) {
            penalty = new double[k];
            for (int p = 0; p < k; p++) {
                penalty[p] = kappa * cost.cost(p, b, nowMillis);
            }
        }
        double[] theta = new double[k];
        for (int p = 0; p < k; p++) {
            theta[p] = decisionDraws.sample(alpha[p], beta[p]);
            if (penalty != null) {
                theta[p] -= penalty[p];
            }
        }
        int best = 0;
        for (int i = 1; i < n; i++) {
            if (theta[allowed[i]] > theta[allowed[best]]) {
                best = i;
            }
        }
        boolean explore = exploreRng.nextDouble() < config.explore();
        int chosen = explore ? exploreRng.nextInt(n) : best;

        for (int p = 0; p < k; p++) {
            for (int i = 0; i < draws[p].length; i++) {
                draws[p][i] = propensityDraws.sample(alpha[p], beta[p]);
                if (penalty != null) {
                    draws[p][i] -= penalty[p];
                }
            }
        }
        double[][] eligibleDraws = draws;
        if (n < k) {
            eligibleDraws = new double[n][];
            for (int i = 0; i < n; i++) {
                eligibleDraws[i] = draws[allowed[i]];
            }
        }
        double argmax = ArgmaxPropensity.estimate(eligibleDraws)[chosen];
        double propensity = (1 - config.explore()) * argmax + config.explore() / n;

        List<Decision.Candidate> candidates = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            candidates.add(new Decision.Candidate(psps.get(allowed[i]), theta[allowed[i]]));
        }
        return new Decision(name, candidates, psps.get(allowed[chosen]), propensity,
                explore ? "explore" : "highest posterior draw");
    }

    /** κ, the weight of the feedback-cost term (0 when there is none). */
    public double kappa() {
        return cost == null ? 0 : kappa;
    }

    @Override
    public List<String> psps() {
        return psps;
    }

    @Override
    public void posterior(PaymentMethod method, String bank, long nowMillis, double[] alpha, double[] beta) {
        if (alpha.length < psps.size() || beta.length < psps.size()) {
            throw new IllegalArgumentException("need one slot per PSP");
        }
        int m = method.ordinal();
        Integer b = bankIndex.get(bank);
        for (int p = 0; p < psps.size(); p++) {
            posterior(p, m, b, nowMillis, alpha, beta);
        }
    }

    /** Posterior Beta(alpha, beta) of PSP p for method m and bank b (null: unknown bank), at {@code now}. */
    void posterior(int p, int m, Integer b, long now, double[] alpha, double[] beta) {
        PseudoCounts extra = pending == null ? null : pending.pseudoCounts(now);
        double a = 1 + pspStats.successes(p, now);
        double f = 1 + pspStats.failures(p, now);
        if (extra != null) {
            a += extra.pspSuccesses(p);
            f += extra.pspFailures(p);
        }
        int methodKey = p * METHODS + m;
        double mean = a / (a + f);
        a = config.priorStrength() * mean + methodStats.successes(methodKey, now);
        f = config.priorStrength() * (1 - mean) + methodStats.failures(methodKey, now);
        if (extra != null) {
            a += extra.methodSuccesses(methodKey);
            f += extra.methodFailures(methodKey);
        }
        if (b != null) {
            int bankKey = methodKey * banks.size() + b;
            mean = a / (a + f);
            a = config.priorStrength() * mean + bankStats.successes(bankKey, now);
            f = config.priorStrength() * (1 - mean) + bankStats.failures(bankKey, now);
            if (extra != null) {
                a += extra.bankSuccesses(bankKey);
                f += extra.bankFailures(bankKey);
            }
        }
        alpha[p] = a;
        beta[p] = f;
    }

    @Override
    public void observe(ObservedOutcome outcome) {
        if (pending != null) {
            pending.observe(outcome);
        }
        if (cost != null) {
            cost.observe(outcome);
        }
        int reward = outcome.reward();
        Integer p = pspIndex.get(outcome.psp());
        if (reward < 0 || p == null) {
            return;
        }
        boolean success = reward == 1;
        long t = outcome.timeMillis();
        int methodKey = p * METHODS + outcome.method().ordinal();
        pspStats.record(p, t, success);
        methodStats.record(methodKey, t, success);
        Integer b = bankIndex.get(outcome.bank());
        if (b != null) {
            bankStats.record(methodKey * banks.size() + b, t, success);
        }
    }
}
