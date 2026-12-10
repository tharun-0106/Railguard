package io.railguard.core.posterior;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import io.railguard.core.outcome.Outcome;
import io.railguard.core.payment.PaymentMethod;
import io.railguard.core.posterior.ResolutionSurvival.Kind;
import io.railguard.core.routing.ObservedOutcome;
import io.railguard.core.routing.ObservedOutcome.Source;
import io.railguard.core.routing.PseudoCounts;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** {@link FractionalImputation} and the {@link LambdaPenalty} ablation. */
class PendingAwarePosteriorsTest {

    static final List<String> PSPS = ResolutionSurvivalTest.PSPS;
    static final List<String> BANKS = ResolutionSurvivalTest.BANKS;
    static final long T0 = ResolutionSurvivalTest.T0; // a multiple of the 5 s refresh
    static final double HALF_LIFE = 900_000;
    static final Outcome TECH = ResolutionSurvivalTest.TECH;
    static final int METHODS = PaymentMethod.values().length;

    static ObservedOutcome seen(long t, Source source, long attempt, String psp, String bank, Outcome outcome) {
        return new ObservedOutcome(t, source, attempt, attempt, psp, bank, PaymentMethod.UPI_INTENT, outcome);
    }

    static ObservedOutcome response(long t, long attempt, String psp, String bank, Outcome outcome) {
        return seen(t, Source.RESPONSE, attempt, psp, bank, outcome);
    }

    static ObservedOutcome webhook(long t, long attempt, String psp, String bank, Outcome outcome) {
        return seen(t, Source.WEBHOOK, attempt, psp, bank, outcome);
    }

    static int methodKey(int psp) {
        return psp * METHODS + PaymentMethod.UPI_INTENT.ordinal();
    }

    static int bankKey(int psp, int bank) {
        return methodKey(psp) * BANKS.size() + bank;
    }

    static double weight(long age) {
        return Math.pow(2, -age / HALF_LIFE);
    }

    static FractionalImputation imputation() {
        return new FractionalImputation(PSPS, BANKS, HALF_LIFE,
                new FractionalImputation.Config(30_000, 5_000, ResolutionSurvivalTest.EXACT));
    }

    /** Teaches it that pending attempts on psp-a end in success and timeouts in failure. */
    static void train(FractionalImputation f, long t) {
        for (long id = 0; id < 20; id++) {
            f.observe(response(t, id, "psp-a", "bank-a", id < 10 ? Outcome.PENDING : Outcome.TIMEOUT));
        }
        for (long id = 0; id < 20; id++) {
            f.observe(webhook(t + 500, id, "psp-a", "bank-a", id < 10 ? Outcome.SUCCESS : TECH));
        }
    }

    // --- fractional imputation ---

    @Test
    void attemptsYoungerThanTheMinimumAgeAreNotImputed() {
        FractionalImputation f = imputation();
        f.observe(response(T0, 1, "psp-a", "bank-a", Outcome.PENDING));

        PseudoCounts young = f.pseudoCounts(T0 + 25_000);
        assertThat(young.pspSuccesses(0) + young.pspFailures(0)).isZero();

        PseudoCounts old = f.pseudoCounts(T0 + 30_000);
        assertThat(old.pspSuccesses(0) + old.pspFailures(0)).isCloseTo(weight(30_000), within(1e-9));
    }

    @Test
    void pseudoCountsAreTheSumOfQAndFailureSharesAtEveryLevel() {
        FractionalImputation f = new FractionalImputation(PSPS, BANKS, HALF_LIFE, FractionalImputation.Config.defaults());
        // history: half of psp-a's pending attempts succeed
        for (long id = 0; id < 100; id++) {
            f.observe(response(T0, id, "psp-a", "bank-a", Outcome.PENDING));
        }
        for (long id = 0; id < 100; id++) {
            f.observe(webhook(T0 + 20_000, id, "psp-a", "bank-a", id % 2 == 0 ? Outcome.SUCCESS : TECH));
        }
        long start = T0 + 60_000;
        f.observe(response(start, 200, "psp-a", "bank-a", Outcome.PENDING));
        f.observe(response(start + 10_000, 201, "psp-a", "bank-b", Outcome.PENDING));
        f.observe(response(start + 20_000, 202, "psp-a", "bank-z", Outcome.TIMEOUT));
        long now = start + 120_000;

        PseudoCounts c = f.pseudoCounts(now);

        ResolutionSurvival s = f.survival();
        double expectedS = weight(120_000) * s.eventualSuccess("psp-a", "bank-a", Kind.PENDING, 120_000)
                + weight(110_000) * s.eventualSuccess("psp-a", "bank-b", Kind.PENDING, 110_000)
                + weight(100_000) * s.eventualSuccess("psp-a", "bank-z", Kind.TIMEOUT, 100_000);
        double expectedF = weight(120_000) * s.eventualFailure("psp-a", "bank-a", Kind.PENDING, 120_000)
                + weight(110_000) * s.eventualFailure("psp-a", "bank-b", Kind.PENDING, 110_000)
                + weight(100_000) * s.eventualFailure("psp-a", "bank-z", Kind.TIMEOUT, 100_000);
        assertThat(c.pspSuccesses(0)).isCloseTo(expectedS, within(1e-12));
        assertThat(c.pspFailures(0)).isCloseTo(expectedF, within(1e-12));
        assertThat(c.methodSuccesses(methodKey(0))).isCloseTo(expectedS, within(1e-12));
        // the unknown bank reaches the PSP and method levels only
        assertThat(c.bankSuccesses(bankKey(0, 0)) + c.bankSuccesses(bankKey(0, 1)))
                .isCloseTo(expectedS - weight(100_000) * s.eventualSuccess("psp-a", "bank-z", Kind.TIMEOUT, 100_000),
                        within(1e-12));
        assertThat(c.pspSuccesses(1) + c.pspFailures(1)).isZero();
        assertThat(s.eventualSuccess("psp-a", "bank-a", Kind.PENDING, 120_000)).isBetween(0.3, 0.7);
    }

    @Test
    void timeoutsUseTheTimeoutCurve() {
        FractionalImputation f = new FractionalImputation(PSPS, BANKS, HALF_LIFE,
                new FractionalImputation.Config(0, 5_000, ResolutionSurvivalTest.EXACT));
        train(f, T0);
        f.observe(response(T0 + 1_000, 100, "psp-a", "bank-a", Outcome.PENDING));
        f.observe(response(T0 + 1_000, 101, "psp-a", "bank-a", Outcome.TIMEOUT));

        PseudoCounts c = f.pseudoCounts(T0 + 1_500); // age 500 ms: the bin the training resolved in

        // The pending attempt is imputed as a success and the timeout as a failure: r = 10 / 10.5 of each (an
        // open attempt is itself half at risk in its bin), the rest split by the 0.5 prior. So one success and
        // one failure in total; had the timeout used the pending curve it would be 2r + (1 - r) successes.
        double r = 10 / 10.5;
        assertThat(c.pspSuccesses(0)).isCloseTo(weight(500), within(1e-6));
        assertThat(c.pspFailures(0)).isCloseTo(weight(500), within(1e-6));
        assertThat(f.survival().eventualSuccess("psp-a", "bank-a", Kind.PENDING, 500))
                .isCloseTo(r + (1 - r) * 0.5, within(1e-6));
        assertThat(f.survival().eventualSuccess("psp-a", "bank-a", Kind.TIMEOUT, 500))
                .isCloseTo((1 - r) * 0.5, within(1e-6));
    }

    @Test
    void resolvedAttemptsLeaveAtTheNextRefresh() {
        FractionalImputation f = imputation();
        f.observe(response(T0, 1, "psp-a", "bank-a", Outcome.PENDING));
        assertThat(f.pseudoCounts(T0 + 40_000).pspSuccesses(0)).isPositive();

        f.observe(webhook(T0 + 41_000, 1, "psp-a", "bank-a", TECH));
        assertThat(f.openCount()).isZero();
        // same 5 s window: still the counts computed at T0 + 40 s
        assertThat(f.pseudoCounts(T0 + 42_000).pspSuccesses(0)).isPositive();
        PseudoCounts after = f.pseudoCounts(T0 + 45_000);
        assertThat(after.pspSuccesses(0) + after.pspFailures(0)).isZero();
    }

    @Test
    void ignoresUnknownPspsLaterPendingAnswersAndUnopenedResolutions() {
        FractionalImputation f = imputation();
        f.observe(response(T0, 1, "psp-z", "bank-a", Outcome.PENDING));
        f.observe(seen(T0, Source.STATUS_CHECK, 2, "psp-a", "bank-a", Outcome.PENDING));
        f.observe(webhook(T0, 3, "psp-a", "bank-a", Outcome.SUCCESS));
        f.observe(response(T0, 4, "psp-a", "bank-a", Outcome.SUCCESS));

        assertThat(f.openCount()).isZero();
        assertThat(f.survival().openCount()).isZero();
    }

    @Test
    void sameStreamGivesIdenticalPseudoCounts() {
        FractionalImputation a = imputation();
        FractionalImputation b = imputation();
        for (long i = 0; i < 2_000; i++) {
            long t = T0 + i * 1_000;
            for (FractionalImputation f : List.of(a, b)) {
                f.observe(response(t, i, PSPS.get((int) (i % 2)), BANKS.get((int) (i / 3 % 2)),
                        i % 5 == 0 ? Outcome.TIMEOUT : Outcome.PENDING));
                if (i >= 40 && i % 3 != 0) {
                    f.observe(webhook(t, i - 40, PSPS.get((int) ((i - 40) % 2)), "bank-a",
                            i % 4 == 0 ? TECH : Outcome.SUCCESS));
                }
            }
            PseudoCounts ca = a.pseudoCounts(t);
            PseudoCounts cb = b.pseudoCounts(t);
            for (int p = 0; p < 2; p++) {
                assertThat(ca.bankSuccesses(bankKey(p, 1))).isEqualTo(cb.bankSuccesses(bankKey(p, 1)));
                assertThat(ca.pspFailures(p)).isEqualTo(cb.pspFailures(p));
            }
        }
    }

    // --- lambda penalty ---

    @ParameterizedTest
    @CsvSource({
        "89999, 0", // younger than τ: nothing
        "90000, 1", // τ reached: λ failures
        "600000, 1",
    })
    void lambdaPenaltyAddsLambdaFailuresAfterTau(long age, int penalised) {
        LambdaPenalty l = new LambdaPenalty(PSPS, BANKS, HALF_LIFE, LambdaPenalty.Config.defaults());
        l.observe(response(T0, 1, "psp-b", "bank-b", Outcome.PENDING));

        PseudoCounts c = l.pseudoCounts(T0 + age);

        double expected = penalised * 0.5 * weight(age);
        assertThat(c.pspFailures(1)).isCloseTo(expected, within(1e-12));
        assertThat(c.methodFailures(methodKey(1))).isCloseTo(expected, within(1e-12));
        assertThat(c.bankFailures(bankKey(1, 1))).isCloseTo(expected, within(1e-12));
        assertThat(c.pspSuccesses(1)).isZero();
        assertThat(c.pspFailures(0)).isZero();
    }

    @Test
    void lambdaPenaltyStopsOnceResolved() {
        LambdaPenalty l = new LambdaPenalty(PSPS, BANKS, HALF_LIFE, LambdaPenalty.Config.defaults());
        l.observe(response(T0, 1, "psp-a", "bank-a", Outcome.TIMEOUT));
        assertThat(l.pseudoCounts(T0 + 100_000).pspFailures(0)).isPositive();

        l.observe(webhook(T0 + 101_000, 1, "psp-a", "bank-a", Outcome.SUCCESS));

        assertThat(l.pseudoCounts(T0 + 105_000).pspFailures(0)).isZero();
        assertThat(l.name()).isEqualTo("lambda-penalty");
    }
}
