package io.railguard.core.routing;

import static io.railguard.core.routing.BaselinePoliciesTest.PSPS;
import static io.railguard.core.routing.BaselinePoliciesTest.T0;
import static io.railguard.core.routing.BaselinePoliciesTest.TECH;
import static io.railguard.core.routing.BaselinePoliciesTest.ctx;
import static io.railguard.core.routing.BaselinePoliciesTest.seen;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import io.railguard.core.outcome.Outcome;
import io.railguard.core.payment.PaymentMethod;
import io.railguard.core.posterior.FractionalImputation;
import io.railguard.core.posterior.LambdaPenalty;
import java.util.List;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

class ThompsonSamplingTest {

    static final List<String> BANKS = List.of("bank-a", "bank-b");
    static final ThompsonSampling.Config CONFIG = ThompsonSampling.Config.defaults();

    static ThompsonSampling ts(long seed) {
        return new ThompsonSampling(PSPS, BANKS, CONFIG, new SplittableRandom(seed), new SplittableRandom(seed + 1),
                new SplittableRandom(seed + 2));
    }

    static void feed(ThompsonSampling ts, String psp, PaymentMethod m, String bank, int successes, int failures, long t) {
        for (int i = 0; i < successes; i++) {
            ts.observe(seen(t, psp, m, bank, Outcome.SUCCESS));
        }
        for (int i = 0; i < failures; i++) {
            ts.observe(seen(t, psp, m, bank, TECH));
        }
    }

    static double mean(ThompsonSampling ts, int psp, PaymentMethod m, String bank, long now) {
        double[] a = new double[PSPS.size()];
        double[] b = new double[PSPS.size()];
        Integer bankIndex = BANKS.contains(bank) ? BANKS.indexOf(bank) : null;
        ts.posterior(psp, m.ordinal(), bankIndex, now, a, b);
        return a[psp] / (a[psp] + b[psp]);
    }

    @Test
    void segmentWithoutDataFallsBackToItsParents() {
        ThompsonSampling ts = ts(1);
        feed(ts, "psp-a", PaymentMethod.UPI_INTENT, "bank-a", 90, 10, T0);

        // Same PSP, other method and bank: only the PSP level has data (prior 1+90 / 2+100)
        assertThat(mean(ts, 0, PaymentMethod.CARD, "bank-b", T0)).isCloseTo(91.0 / 102, within(1e-9));
        // A PSP with no data at all keeps the uniform prior mean
        assertThat(mean(ts, 1, PaymentMethod.CARD, "bank-b", T0)).isCloseTo(0.5, within(1e-9));
    }

    @Test
    void segmentWithPlentyOfDataFollowsItsOwnRate() {
        ThompsonSampling ts = ts(1);
        feed(ts, "psp-a", PaymentMethod.UPI_INTENT, "bank-a", 2000, 0, T0);
        feed(ts, "psp-a", PaymentMethod.UPI_INTENT, "bank-b", 0, 2000, T0);

        assertThat(mean(ts, 0, PaymentMethod.UPI_INTENT, "bank-a", T0)).isGreaterThan(0.99);
        assertThat(mean(ts, 0, PaymentMethod.UPI_INTENT, "bank-b", T0)).isLessThan(0.01);
    }

    @Test
    void unknownBankUsesThePspMethodLevel() {
        ThompsonSampling ts = ts(1);
        feed(ts, "psp-a", PaymentMethod.UPI_INTENT, "bank-a", 50, 50, T0);

        double atMethodLevel = mean(ts, 0, PaymentMethod.UPI_INTENT, "bank-z", T0);

        assertThat(atMethodLevel).isCloseTo(0.5, within(1e-9));
        assertThat(ts.route(ctx(1, PaymentMethod.UPI_INTENT, "bank-z"), T0).propensity()).isPositive();
    }

    @Test
    void evidenceDecaysWithTheHalfLife() {
        ThompsonSampling ts = ts(1);
        feed(ts, "psp-a", PaymentMethod.UPI_INTENT, "bank-a", 0, 1000, T0);
        double fresh = mean(ts, 0, PaymentMethod.UPI_INTENT, "bank-a", T0);
        double old = mean(ts, 0, PaymentMethod.UPI_INTENT, "bank-a", T0 + 20 * (long) CONFIG.halfLifeMillis());

        assertThat(fresh).isLessThan(0.01);
        assertThat(old).isCloseTo(0.5, within(0.01));
    }

    @Test
    void businessDeclinesAndUnresolvedOutcomesTeachNothing() {
        ThompsonSampling ts = ts(1);
        ts.observe(seen(T0, "psp-a", PaymentMethod.UPI_INTENT, "bank-a", BaselinePoliciesTest.BUSINESS));
        ts.observe(seen(T0, "psp-a", PaymentMethod.UPI_INTENT, "bank-a", Outcome.PENDING));
        ts.observe(seen(T0, "psp-a", PaymentMethod.UPI_INTENT, "bank-a", Outcome.TIMEOUT));

        assertThat(mean(ts, 0, PaymentMethod.UPI_INTENT, "bank-a", T0)).isEqualTo(0.5);
    }

    @Test
    void routesAwayFromAFailingPspAndLogsAFlooredPropensity() {
        ThompsonSampling ts = ts(1);
        feed(ts, "psp-a", PaymentMethod.UPI_INTENT, "bank-a", 50, 950, T0);
        feed(ts, "psp-b", PaymentMethod.UPI_INTENT, "bank-a", 990, 10, T0);
        feed(ts, "psp-c", PaymentMethod.UPI_INTENT, "bank-a", 500, 500, T0);
        feed(ts, "psp-d", PaymentMethod.UPI_INTENT, "bank-a", 500, 500, T0);
        double floor = CONFIG.explore() / PSPS.size();
        int toB = 0;
        for (int i = 0; i < 2000; i++) {
            Decision d = ts.route(ctx(i, PaymentMethod.UPI_INTENT, "bank-a"), T0 + 1);
            assertThat(d.propensity()).isBetween(floor, 1.0);
            assertThat(d.policy()).isEqualTo("ts");
            assertThat(d.candidates()).hasSize(4);
            if (d.chosenPsp().equals("psp-b")) {
                toB++;
                assertThat(d.propensity()).isCloseTo(1 - CONFIG.explore() + floor, within(1e-6));
            } else {
                assertThat(d.propensity()).isCloseTo(floor, within(1e-6));
            }
        }
        assertThat(toB / 2000.0).isCloseTo(1 - CONFIG.explore() + floor, within(0.02));
    }

    /** For a fixed posterior, how often each PSP is chosen matches the mean propensity logged for it. */
    @Test
    void loggedPropensitiesMatchChoiceFrequencies() {
        ThompsonSampling ts = ts(11);
        feed(ts, "psp-a", PaymentMethod.CARD, "bank-a", 18, 6, T0);
        feed(ts, "psp-b", PaymentMethod.CARD, "bank-a", 15, 5, T0);
        feed(ts, "psp-c", PaymentMethod.CARD, "bank-a", 9, 6, T0);
        int n = 40_000;
        int[] count = new int[4];
        double[] propensitySum = new double[4];
        for (int i = 0; i < n; i++) {
            Decision d = ts.route(ctx(i, PaymentMethod.CARD, "bank-a"), T0);
            int p = PSPS.indexOf(d.chosenPsp());
            count[p]++;
            propensitySum[p] += d.propensity();
        }
        for (int p = 0; p < 4; p++) {
            double frequency = (double) count[p] / n;
            double meanPropensity = propensitySum[p] / count[p];
            double sd = Math.sqrt(frequency * (1 - frequency) / n);
            assertThat(meanPropensity).as("psp %d", p).isCloseTo(frequency, within(5 * sd + 0.005));
        }
    }

    @Test
    void sameSeedsGiveTheSameDecisions() {
        ThompsonSampling a = ts(42);
        ThompsonSampling b = ts(42);
        for (int i = 0; i < 500; i++) {
            Outcome o = i % 7 == 0 ? TECH : Outcome.SUCCESS;
            String psp = PSPS.get(i % 4);
            a.observe(seen(T0 + i, psp, PaymentMethod.UPI_COLLECT, "bank-b", o));
            b.observe(seen(T0 + i, psp, PaymentMethod.UPI_COLLECT, "bank-b", o));
            assertThat(a.route(ctx(i, PaymentMethod.UPI_COLLECT, "bank-b"), T0 + i))
                    .isEqualTo(b.route(ctx(i, PaymentMethod.UPI_COLLECT, "bank-b"), T0 + i));
        }
    }

    @Test
    void propensitySampleCountNeverChangesTheChoice() {
        ThompsonSampling few = new ThompsonSampling(PSPS, BANKS, new ThompsonSampling.Config(900_000, 10, 0.02, 4),
                new SplittableRandom(5), new SplittableRandom(6), new SplittableRandom(7));
        ThompsonSampling many = new ThompsonSampling(PSPS, BANKS, new ThompsonSampling.Config(900_000, 10, 0.02, 64),
                new SplittableRandom(5), new SplittableRandom(6), new SplittableRandom(7));
        for (int i = 0; i < 300; i++) {
            assertThat(few.route(ctx(i, PaymentMethod.CARD, "bank-a"), T0).chosenPsp())
                    .isEqualTo(many.route(ctx(i, PaymentMethod.CARD, "bank-a"), T0).chosenPsp());
        }
    }

    // --- pending-aware variants ---

    static ThompsonSampling pendingAware(long seed, PendingAwarePosterior pending) {
        return new ThompsonSampling(PSPS, BANKS, CONFIG, "ts-pa", pending, new SplittableRandom(seed),
                new SplittableRandom(seed + 1), new SplittableRandom(seed + 2));
    }

    static FractionalImputation imputation() {
        return new FractionalImputation(PSPS, BANKS, CONFIG.halfLifeMillis(), FractionalImputation.Config.defaults());
    }

    static ObservedOutcome attempt(long t, ObservedOutcome.Source source, long id, String psp, Outcome outcome) {
        return new ObservedOutcome(t, source, id, id, psp, "bank-a", PaymentMethod.UPI_INTENT, outcome);
    }

    /**
     * Equal resolved history on every PSP; pending attempts have so far ended in failure; then psp-a's
     * attempts pile up in pending. Returns the time to route at.
     */
    static long pendingPileUp(List<RoutingPolicy> policies) {
        for (RoutingPolicy policy : policies) {
            for (String psp : PSPS) {
                for (int i = 0; i < 300; i++) {
                    policy.observe(seen(T0, psp, PaymentMethod.UPI_INTENT, "bank-a", Outcome.SUCCESS));
                }
                for (int i = 0; i < 10; i++) {
                    policy.observe(seen(T0, psp, PaymentMethod.UPI_INTENT, "bank-a", TECH));
                }
            }
            for (long id = 100; id < 120; id++) {
                policy.observe(attempt(T0, ObservedOutcome.Source.RESPONSE, id, PSPS.get((int) (id % 4)), Outcome.PENDING));
            }
            for (long id = 100; id < 120; id++) {
                policy.observe(attempt(T0 + 10_000, ObservedOutcome.Source.WEBHOOK, id, PSPS.get((int) (id % 4)), TECH));
            }
            for (long id = 1_000; id < 1_200; id++) {
                policy.observe(attempt(T0 + 20_000, ObservedOutcome.Source.RESPONSE, id, "psp-a", Outcome.PENDING));
            }
        }
        return T0 + 80_000;
    }

    static double shareTo(RoutingPolicy policy, String psp, long now) {
        int n = 2_000;
        int count = 0;
        for (int i = 0; i < n; i++) {
            if (policy.route(ctx(i, PaymentMethod.UPI_INTENT, "bank-a"), now).chosenPsp().equals(psp)) {
                count++;
            }
        }
        return (double) count / n;
    }

    @Test
    void movesTrafficAwayFromAPspWhosePendingAttemptsPileUpBeforeAnyResolves() {
        ThompsonSampling standard = ts(3);
        ThompsonSampling aware = pendingAware(3, imputation());
        long now = pendingPileUp(List.of(standard, aware));

        double standardShare = shareTo(standard, "psp-a", now);
        double awareShare = shareTo(aware, "psp-a", now);

        assertThat(standardShare).isBetween(0.15, 0.35);
        assertThat(awareShare).isLessThan(0.03);
    }

    @Test
    void lambdaPenaltyAlsoPenalisesOldPendingAttempts() {
        ThompsonSampling penalised = new ThompsonSampling(PSPS, BANKS, CONFIG, "ts-lambda",
                new LambdaPenalty(PSPS, BANKS, CONFIG.halfLifeMillis(), LambdaPenalty.Config.defaults()),
                new SplittableRandom(3), new SplittableRandom(4), new SplittableRandom(5));
        long now = pendingPileUp(List.of(penalised)) + 60_000; // past τ = 90 s

        assertThat(shareTo(penalised, "psp-a", now)).isLessThan(0.03);
        assertThat(penalised.route(ctx(1, PaymentMethod.UPI_INTENT, "bank-a"), now).policy()).isEqualTo("ts-lambda");
    }

    @Test
    void pendingAwareDecisionsLogAFlooredPropensityAndTheirName() {
        ThompsonSampling aware = pendingAware(9, imputation());
        long now = pendingPileUp(List.of(aware));
        double floor = CONFIG.explore() / PSPS.size();
        for (int i = 0; i < 500; i++) {
            Decision d = aware.route(ctx(i, PaymentMethod.UPI_INTENT, "bank-a"), now + i);
            assertThat(d.policy()).isEqualTo("ts-pa");
            assertThat(d.propensity()).isBetween(floor, 1.0);
            assertThat(d.candidates()).hasSize(4);
        }
    }

    /** With nothing pending, the pending-aware variant decides exactly like standard TS on the same streams. */
    @Test
    void withoutPendingAttemptsThePendingAwareVariantIsStandardThompsonSampling() {
        ThompsonSampling standard = ts(21);
        ThompsonSampling aware = pendingAware(21, imputation());
        ThompsonSampling nullPending = new ThompsonSampling(PSPS, BANKS, CONFIG, ThompsonSampling.NAME, null,
                new SplittableRandom(21), new SplittableRandom(22), new SplittableRandom(23));
        for (int i = 0; i < 500; i++) {
            Outcome o = i % 6 == 0 ? TECH : Outcome.SUCCESS;
            String psp = PSPS.get(i % 4);
            for (ThompsonSampling policy : List.of(standard, aware, nullPending)) {
                policy.observe(seen(T0 + i * 1_000L, psp, PaymentMethod.UPI_INTENT, "bank-b", o));
            }
            Decision expected = standard.route(ctx(i, PaymentMethod.UPI_INTENT, "bank-b"), T0 + i * 1_000L);
            Decision got = aware.route(ctx(i, PaymentMethod.UPI_INTENT, "bank-b"), T0 + i * 1_000L);
            assertThat(got.chosenPsp()).isEqualTo(expected.chosenPsp());
            assertThat(got.propensity()).isEqualTo(expected.propensity());
            assertThat(got.candidates()).isEqualTo(expected.candidates());
            assertThat(nullPending.route(ctx(i, PaymentMethod.UPI_INTENT, "bank-b"), T0 + i * 1_000L))
                    .isEqualTo(expected);
        }
    }

    @Test
    void segmentPosteriorIsThePosteriorRoutingSamplesFrom() {
        ThompsonSampling ts = ts(5);
        feed(ts, "psp-a", PaymentMethod.UPI_INTENT, "bank-a", 40, 9, T0);
        feed(ts, "psp-b", PaymentMethod.UPI_INTENT, "bank-b", 7, 3, T0);
        SegmentPosterior view = ts;
        assertThat(view.psps()).isEqualTo(PSPS);
        for (String bank : List.of("bank-a", "bank-b", "bank-unknown")) {
            double[] a = new double[PSPS.size()];
            double[] b = new double[PSPS.size()];
            view.posterior(PaymentMethod.UPI_INTENT, bank, T0 + 60_000, a, b);
            for (int p = 0; p < PSPS.size(); p++) {
                assertThat(a[p] / (a[p] + b[p])).isEqualTo(mean(ts, p, PaymentMethod.UPI_INTENT, bank, T0 + 60_000));
            }
        }
    }
}
