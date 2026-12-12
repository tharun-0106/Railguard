package io.railguard.core.resolution;

import io.railguard.core.health.HealthDetector;
import io.railguard.core.outcome.Outcome;
import io.railguard.core.payment.PaymentMethod;
import io.railguard.core.posterior.ResolutionSurvival;
import io.railguard.core.routing.SegmentPosterior;
import io.railguard.core.stats.BetaSampler;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.SplittableRandom;

/**
 * Value-of-information status-check allocator (DESIGN §8.4):
 * {@code score(i) = w_u·U(i) + w_v·P_resolved(i)·V̂(p, seg)}.
 *
 * <ul>
 *   <li><b>U(i), urgency</b> = (½·[customer waiting] + ½·min(1, age_c / SLA)) × checks left / cap, with
 *       age_c the age since creation. Without a customer-initiated signal, "waiting" is age_c &lt; SLA.</li>
 *   <li><b>P_resolved(i)</b> = 1 − S(a) / S(a_last): a is the age since the pending or timeout response,
 *       a_last the age at the last check (0 if none), S the survival this allocator estimates itself
 *       from what the router observes, per (PSP, bank, kind).</li>
 *   <li><b>V(p, seg)</b> = ΔVar · r · (1 + σ): ΔVar the expected drop of the routing posterior's Beta
 *       variance from one more observation; r = P(θₚ ≥ max_q θ_q − margin), the decision relevance,
 *       from Monte Carlo draws of the same posterior; σ the outage detector's suspicion of p or (p, b).
 *       V̂ = V / max V over the candidates scored together, so both terms lie in [0, 1].</li>
 * </ul>
 *
 * <p>ΔVar · r is cached per segment (method, bank) for {@code refreshMillis}, as are the survival
 * estimates; σ is read live. With {@code w_v = 0} (the urgency-only ablation) V is never computed and
 * the random stream is never used. Deterministic: segments are computed in candidate order from one
 * seeded stream, and hashed maps are used for lookup only.
 */
public final class VoiAllocator implements CheckAllocator {

    public static final String NAME = "voi";
    public static final String URGENCY_ONLY_NAME = "voi-u";

    /**
     * @param wUrgency       w_u
     * @param wValue         w_v (0: urgency only)
     * @param slaMillis      user-facing resolution target; also how long a customer is taken to be waiting
     * @param nearBestMargin a PSP within this success probability of the best counts as relevant
     * @param relevanceDraws Monte Carlo draws per PSP for the relevance estimate
     * @param refreshMillis  how long survival estimates and segment values are reused
     */
    public record Config(double wUrgency, double wValue, long slaMillis, double nearBestMargin, int relevanceDraws,
            long refreshMillis) {
        public Config {
            if (!(wUrgency >= 0) || !(wValue >= 0) || Double.isInfinite(wUrgency) || Double.isInfinite(wValue)
                    || wUrgency + wValue == 0) {
                throw new IllegalArgumentException("weights must be finite, non-negative and not both 0");
            }
            if (slaMillis <= 0 || refreshMillis <= 0 || relevanceDraws <= 0) {
                throw new IllegalArgumentException("slaMillis, refreshMillis and relevanceDraws must be positive");
            }
            if (!(nearBestMargin >= 0 && nearBestMargin < 1)) {
                throw new IllegalArgumentException("nearBestMargin must be in [0, 1): " + nearBestMargin);
            }
        }

        /** Fixed before any run, not tuned: w_u = w_v = 1, SLA 10 min, margin 0.01, 64 draws, 5-s refresh. */
        public static Config defaults() {
            return new Config(1, 1, 600_000, 0.01, 64, 5_000);
        }

        /** The ablation: the defaults with w_v = 0. */
        public static Config urgencyOnly() {
            return new Config(1, 0, 600_000, 0.01, 64, 5_000);
        }
    }

    private record SegmentValue(long computedAt, double[] value) {}

    private final Config config;
    private final SegmentPosterior posterior;
    private final HealthDetector detector;
    private final ResolutionSurvival survival;
    private final BetaSampler draws;
    private final int checksPerWindow;
    private final int k;
    // ΔVar · r per PSP, by segment. Lookup only, never iterated.
    private final Map<String, SegmentValue> segments = new HashMap<>();
    private final double[] alpha;
    private final double[] beta;
    private final double[][] theta;
    private long nextSurvivalRefresh = Long.MIN_VALUE;

    /**
     * @param posterior       the routing policy's posterior
     * @param detector        the outage detector whose suspicion weights the value
     * @param banks           payer banks the survival estimator keeps apart
     * @param survival        configuration of the allocator's own survival estimator
     * @param checksPerWindow the per-attempt check cap (DESIGN §7)
     * @param relevanceRng    stream for the relevance draws
     */
    public VoiAllocator(Config config, SegmentPosterior posterior, HealthDetector detector, List<String> banks,
            ResolutionSurvival.Config survival, int checksPerWindow, SplittableRandom relevanceRng) {
        this.config = Objects.requireNonNull(config, "config");
        this.posterior = Objects.requireNonNull(posterior, "posterior");
        this.detector = Objects.requireNonNull(detector, "detector");
        this.survival = new ResolutionSurvival(posterior.psps(), banks, survival);
        if (checksPerWindow <= 0) {
            throw new IllegalArgumentException("checksPerWindow must be positive: " + checksPerWindow);
        }
        this.checksPerWindow = checksPerWindow;
        this.draws = new BetaSampler(Objects.requireNonNull(relevanceRng, "relevanceRng"));
        this.k = posterior.psps().size();
        alpha = new double[k];
        beta = new double[k];
        theta = new double[config.relevanceDraws()][k];
    }

    public Config config() {
        return config;
    }

    @Override
    public String name() {
        return config.wValue() == 0 ? URGENCY_ONLY_NAME : NAME;
    }

    @Override
    public void opened(PendingAttempt attempt, long nowMillis) {
        survival.start(attempt.attemptId(), attempt.psp(), attempt.bank(), attempt.kind(), nowMillis);
    }

    @Override
    public void resolved(long attemptId, Outcome outcome, long nowMillis) {
        survival.resolve(attemptId, outcome, nowMillis);
    }

    @Override
    public void score(List<CheckCandidate> candidates, long nowMillis, double[] scores) {
        int n = candidates.size();
        if (scores.length < n) {
            throw new IllegalArgumentException("need one score slot per candidate");
        }
        for (int i = 0; i < n; i++) {
            scores[i] = config.wUrgency() * urgency(candidates.get(i), nowMillis);
        }
        if (config.wValue() == 0 || n == 0) {
            return;
        }
        if (nowMillis >= nextSurvivalRefresh) {
            survival.update(nowMillis);
            nextSurvivalRefresh = Math.floorDiv(nowMillis, config.refreshMillis()) * config.refreshMillis()
                    + config.refreshMillis();
        }
        double[] value = new double[n];
        double max = 0;
        for (int i = 0; i < n; i++) {
            PendingAttempt a = candidates.get(i).attempt();
            int p = posterior.psps().indexOf(a.psp());
            if (p < 0) {
                continue;
            }
            double v = segmentValue(a.method(), a.bank(), nowMillis)[p] * (1 + detector.suspicion(a.psp(), a.bank()));
            value[i] = resolvedProbability(candidates.get(i), nowMillis) * v;
            max = Math.max(max, v);
        }
        if (max <= 0) {
            return;
        }
        for (int i = 0; i < n; i++) {
            scores[i] += config.wValue() * value[i] / max;
        }
    }

    /** U(i). */
    double urgency(CheckCandidate c, long nowMillis) {
        long age = nowMillis - c.attempt().createdAt();
        double waiting = age < config.slaMillis() ? 1 : 0;
        double toSla = Math.min(1.0, Math.max(0, age) / (double) config.slaMillis());
        return (0.5 * waiting + 0.5 * toSla) * Math.min(checksPerWindow, c.checksLeft()) / checksPerWindow;
    }

    /** P_resolved(i), from the survival estimates as of the last refresh. */
    double resolvedProbability(CheckCandidate c, long nowMillis) {
        PendingAttempt a = c.attempt();
        long age = Math.max(0, nowMillis - a.respondedAt());
        long lastAge = c.lastCheckAt() == CheckCandidate.NEVER ? 0 : Math.max(0, c.lastCheckAt() - a.respondedAt());
        double before = survival.survival(a.psp(), a.bank(), a.kind(), Math.min(lastAge, age));
        if (!(before > 0)) {
            return 1;
        }
        double now = survival.survival(a.psp(), a.bank(), a.kind(), age);
        return Math.min(1, Math.max(0, 1 - now / before));
    }

    /** ΔVar · r for every PSP in the segment, computed at most once per refresh period. */
    double[] segmentValue(PaymentMethod method, String bank, long nowMillis) {
        String key = method.name() + '|' + bank;
        SegmentValue cached = segments.get(key);
        if (cached != null && nowMillis - cached.computedAt() < config.refreshMillis()) {
            return cached.value();
        }
        posterior.posterior(method, bank, nowMillis, alpha, beta);
        int m = config.relevanceDraws();
        int[] relevant = new int[k];
        for (int d = 0; d < m; d++) {
            double best = Double.NEGATIVE_INFINITY;
            for (int p = 0; p < k; p++) {
                theta[d][p] = draws.sample(alpha[p], beta[p]);
                best = Math.max(best, theta[d][p]);
            }
            for (int p = 0; p < k; p++) {
                if (theta[d][p] >= best - config.nearBestMargin()) {
                    relevant[p]++;
                }
            }
        }
        double[] value = new double[k];
        for (int p = 0; p < k; p++) {
            value[p] = varianceReduction(alpha[p], beta[p]) * relevant[p] / m;
        }
        segments.put(key, new SegmentValue(nowMillis, value));
        return value;
    }

    /** Expected drop of the Beta(α, β) variance after one more Bernoulli observation. */
    static double varianceReduction(double a, double b) {
        double mean = a / (a + b);
        double expectedAfter = mean * variance(a + 1, b) + (1 - mean) * variance(a, b + 1);
        return Math.max(0, variance(a, b) - expectedAfter);
    }

    static double variance(double a, double b) {
        double s = a + b;
        return a * b / (s * s * (s + 1));
    }
}
