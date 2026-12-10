package io.railguard.core.posterior;

import io.railguard.core.routing.ObservedOutcome;
import io.railguard.core.routing.PseudoCounts;
import java.util.List;
import java.util.Objects;

/**
 * Pending-aware posterior by fractional imputation (DESIGN §8.2). Each attempt the router has not
 * resolved yet, at age a and at least {@code minAgeMillis} old, counts as q(a) of a success and f(a)
 * of a technical failure, where q and f come from {@link ResolutionSurvival} for its (PSP, bank,
 * kind). q + f ≤ 1: the rest is the chance it ends in a business decline, which Thompson sampling
 * would not count either. A PSP whose attempts pile up unresolved at ages where they usually end in
 * failure is penalised before the outcomes arrive.
 */
public final class FractionalImputation extends OpenAttemptsPosterior {

    public static final String NAME = "fractional-imputation";

    /**
     * @param minAgeMillis  attempts younger than this are not imputed
     * @param refreshMillis pseudo-counts and survival estimates are rebuilt when time crosses a multiple of this
     * @param survival      the survival estimator's configuration
     */
    public record Config(long minAgeMillis, long refreshMillis, ResolutionSurvival.Config survival) {
        public Config {
            if (minAgeMillis < 0 || refreshMillis <= 0) {
                throw new IllegalArgumentException("minAgeMillis must be >= 0 and refreshMillis > 0");
            }
            Objects.requireNonNull(survival, "survival");
        }

        /** Fixed before any experiment, not tuned: minimum age 30 s, refresh every 5 s, survival defaults. */
        public static Config defaults() {
            return new Config(30_000, 5_000, ResolutionSurvival.Config.defaults());
        }
    }

    private final ResolutionSurvival survival;

    /**
     * @param weightHalfLifeMillis the routing policy's decay half-life, so imputed and observed counts decay alike
     */
    public FractionalImputation(List<String> psps, List<String> banks, double weightHalfLifeMillis, Config config) {
        super(psps, banks, weightHalfLifeMillis, config.minAgeMillis(), config.refreshMillis());
        this.survival = new ResolutionSurvival(psps, banks, config.survival());
    }

    @Override
    public String name() {
        return NAME;
    }

    /** The survival estimates behind the imputation, as of the last refresh. */
    public ResolutionSurvival survival() {
        return survival;
    }

    @Override
    void opened(OpenAttempt a) {
        survival.start(a.attemptId(), a.psp(), a.bank(), a.kind(), a.startMillis());
    }

    @Override
    void resolved(OpenAttempt a, ObservedOutcome outcome) {
        survival.resolve(a.attemptId(), outcome.outcome(), outcome.timeMillis());
    }

    @Override
    void beforeRefresh(long nowMillis) {
        survival.update(nowMillis);
    }

    @Override
    void contribute(OpenAttempt a, long ageMillis, double weight, PseudoCounts counts) {
        int cell = survival.cell(a.psp(), a.bank(), a.kind());
        counts.add(a.psp(), a.method(), a.bank(), weight * survival.eventualSuccess(cell, ageMillis),
                weight * survival.eventualFailure(cell, ageMillis));
    }
}
