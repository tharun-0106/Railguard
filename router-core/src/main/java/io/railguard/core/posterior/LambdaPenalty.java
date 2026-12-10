package io.railguard.core.posterior;

import io.railguard.core.routing.PseudoCounts;
import java.util.List;

/**
 * Ablation for the pending-aware posterior (DESIGN §8.2): failures += λ for every attempt still
 * unresolved after τ, with no survival model and no success credit. Weighted by the same decay as
 * {@link FractionalImputation}, so the two differ only in what an open attempt is worth.
 */
public final class LambdaPenalty extends OpenAttemptsPosterior {

    public static final String NAME = "lambda-penalty";

    /**
     * @param lambda        failures added per open attempt older than τ
     * @param tauMillis     τ, the age after which an open attempt is penalised
     * @param refreshMillis pseudo-counts are rebuilt when time crosses a multiple of this
     */
    public record Config(double lambda, long tauMillis, long refreshMillis) {
        public Config {
            if (!(lambda > 0) || Double.isInfinite(lambda)) {
                throw new IllegalArgumentException("lambda must be positive: " + lambda);
            }
            if (tauMillis < 0 || refreshMillis <= 0) {
                throw new IllegalArgumentException("tauMillis must be >= 0 and refreshMillis > 0");
            }
        }

        /** Fixed before any experiment, not tuned: λ = 0.5, τ = 90 s (the NPCI minimum check delay), refresh 5 s. */
        public static Config defaults() {
            return new Config(0.5, 90_000, 5_000);
        }
    }

    private final double lambda;

    public LambdaPenalty(List<String> psps, List<String> banks, double weightHalfLifeMillis, Config config) {
        super(psps, banks, weightHalfLifeMillis, config.tauMillis(), config.refreshMillis());
        this.lambda = config.lambda();
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    void contribute(OpenAttempt a, long ageMillis, double weight, PseudoCounts counts) {
        counts.add(a.psp(), a.method(), a.bank(), 0, lambda * weight);
    }
}
