package io.railguard.core.routing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import io.railguard.core.outcome.DeclineCodes;
import io.railguard.core.outcome.Outcome;
import io.railguard.core.payment.PaymentContext;
import io.railguard.core.payment.PaymentMethod;
import java.util.List;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

class BaselinePoliciesTest {

    static final List<String> PSPS = List.of("psp-a", "psp-b", "psp-c", "psp-d");
    static final long T0 = 1_756_684_800_000L;
    static final Outcome TECH = new Outcome.TechnicalDecline(DeclineCodes.UPI_DEBIT_FAILED);
    static final Outcome BUSINESS = new Outcome.BusinessDecline(DeclineCodes.UPI_INSUFFICIENT_FUNDS);

    static PaymentContext ctx(long intent, PaymentMethod method, String bank) {
        return new PaymentContext(intent, method, 10_000, 0, bank, 12);
    }

    static ObservedOutcome seen(long t, String psp, PaymentMethod method, String bank, Outcome outcome) {
        return new ObservedOutcome(t, ObservedOutcome.Source.RESPONSE, 1, 1, psp, bank, method, outcome);
    }

    @Test
    void rewardCountsSuccessAndTechnicalDeclinesOnly() {
        assertThat(seen(T0, "psp-a", PaymentMethod.CARD, "b", Outcome.SUCCESS).reward()).isEqualTo(1);
        assertThat(seen(T0, "psp-a", PaymentMethod.CARD, "b", TECH).reward()).isZero();
        assertThat(seen(T0, "psp-a", PaymentMethod.CARD, "b", BUSINESS).reward()).isEqualTo(-1);
        assertThat(seen(T0, "psp-a", PaymentMethod.CARD, "b", Outcome.PENDING).reward()).isEqualTo(-1);
        assertThat(seen(T0, "psp-a", PaymentMethod.CARD, "b", Outcome.TIMEOUT).reward()).isEqualTo(-1);
    }

    // --- static priority ---

    @Test
    void staticPriorityAlwaysPicksTheFirstWithPropensityOne() {
        StaticPriority policy = new StaticPriority(List.of("psp-c", "psp-b", "psp-a", "psp-d"));
        for (int i = 0; i < 10; i++) {
            policy.observe(seen(T0 + i, "psp-c", PaymentMethod.UPI_INTENT, "bank-a", TECH));
        }

        Decision d = policy.route(ctx(1, PaymentMethod.UPI_INTENT, "bank-a"), T0 + 20);

        assertThat(d.chosenPsp()).isEqualTo("psp-c");
        assertThat(d.propensity()).isEqualTo(1.0);
        assertThat(d.policy()).isEqualTo("static");
        assertThat(d.candidates()).extracting(Decision.Candidate::psp).containsExactly("psp-c", "psp-b", "psp-a", "psp-d");
        assertThat(d.candidates()).extracting(Decision.Candidate::score).containsExactly(4.0, 3.0, 2.0, 1.0);
    }

    @Test
    void staticPriorityRejectsDuplicates() {
        assertThatThrownBy(() -> new StaticPriority(List.of("a", "a"))).isInstanceOf(IllegalArgumentException.class);
    }

    // --- weighted round robin ---

    @Test
    void inverseFeeWeights() {
        double[] w = WeightedRoundRobin.inverseFeeWeights(new long[] {100, 200});

        assertThat(w[0] / (w[0] + w[1])).isCloseTo(2.0 / 3, within(1e-12));
    }

    @Test
    void weightedRoundRobinPropensityIsTheWeightAndFrequenciesMatch() {
        double[] weights = {4, 3, 2, 1};
        WeightedRoundRobin policy = new WeightedRoundRobin(PSPS, weights, new SplittableRandom(7));
        int n = 200_000;
        int[] count = new int[4];
        for (int i = 0; i < n; i++) {
            Decision d = policy.route(ctx(i, PaymentMethod.CARD, "bank-a"), T0);
            int p = PSPS.indexOf(d.chosenPsp());
            count[p]++;
            assertThat(d.propensity()).isEqualTo(weights[p] / 10);
        }
        for (int p = 0; p < 4; p++) {
            double expected = weights[p] / 10;
            double sd = Math.sqrt(expected * (1 - expected) / n);
            assertThat((double) count[p] / n).isCloseTo(expected, within(5 * sd));
        }
    }

    @Test
    void weightedRoundRobinIsDeterministicPerSeed() {
        WeightedRoundRobin a = new WeightedRoundRobin(PSPS, new double[] {1, 1, 1, 1}, new SplittableRandom(3));
        WeightedRoundRobin b = new WeightedRoundRobin(PSPS, new double[] {1, 1, 1, 1}, new SplittableRandom(3));
        for (int i = 0; i < 100; i++) {
            assertThat(a.route(ctx(i, PaymentMethod.CARD, "x"), T0))
                    .isEqualTo(b.route(ctx(i, PaymentMethod.CARD, "x"), T0));
        }
    }

    // --- sliding window ---

    @Test
    void slidingWindowAvoidsAFailingPspAndForgetsAfterTheWindow() {
        SlidingWindowSuccessRate policy = SlidingWindowSuccessRate.withDefaults(PSPS, new SplittableRandom(1));
        for (int i = 0; i < 20; i++) {
            policy.observe(seen(T0 + i, "psp-a", PaymentMethod.UPI_INTENT, "bank-a", TECH));
            policy.observe(seen(T0 + i, "psp-b", PaymentMethod.UPI_INTENT, "bank-a", Outcome.SUCCESS));
        }

        Decision during = greedy(policy, ctx(1, PaymentMethod.UPI_INTENT, "bank-a"), T0 + 60_000);
        Decision otherMethod = greedy(policy, ctx(2, PaymentMethod.CARD, "bank-a"), T0 + 60_000);
        Decision after = greedy(policy, ctx(3, PaymentMethod.UPI_INTENT, "bank-a"), T0 + 5 * 60_000 + 10_000);

        assertThat(during.chosenPsp()).isEqualTo("psp-b");
        assertThat(score(during, "psp-a")).isCloseTo(1.0 / 22, within(1e-12));
        assertThat(score(during, "psp-b")).isCloseTo(21.0 / 22, within(1e-12));
        assertThat(otherMethod.chosenPsp()).isEqualTo("psp-a"); // no CARD data: all tie, first wins
        assertThat(score(after, "psp-a")).isEqualTo(0.5);
        assertThat(after.chosenPsp()).isEqualTo("psp-a");
    }

    @Test
    void slidingWindowIgnoresBusinessDeclinesAndPending() {
        SlidingWindowSuccessRate policy = SlidingWindowSuccessRate.withDefaults(PSPS, new SplittableRandom(1));
        policy.observe(seen(T0, "psp-a", PaymentMethod.CARD, "bank-a", BUSINESS));
        policy.observe(seen(T0, "psp-a", PaymentMethod.CARD, "bank-a", Outcome.PENDING));

        Decision d = policy.route(ctx(1, PaymentMethod.CARD, "bank-a"), T0 + 1);

        assertThat(score(d, "psp-a")).isEqualTo(0.5);
    }

    @Test
    void slidingWindowPropensityIsExactAndMatchesFrequencies() {
        SlidingWindowSuccessRate policy = SlidingWindowSuccessRate.withDefaults(PSPS, new SplittableRandom(5));
        policy.observe(seen(T0, "psp-c", PaymentMethod.CARD, "bank-a", Outcome.SUCCESS));
        int n = 200_000;
        int[] count = new int[4];
        for (int i = 0; i < n; i++) {
            Decision d = policy.route(ctx(i, PaymentMethod.CARD, "bank-a"), T0 + 1);
            int p = PSPS.indexOf(d.chosenPsp());
            count[p]++;
            double expected = p == 2 ? 0.95 + 0.05 / 4 : 0.05 / 4;
            assertThat(d.propensity()).isCloseTo(expected, within(1e-12));
        }
        assertThat((double) count[2] / n).isCloseTo(0.9625, within(0.003));
        assertThat((double) count[0] / n).isCloseTo(0.0125, within(0.002));
    }

    static Decision greedy(SlidingWindowSuccessRate policy, PaymentContext c, long t) {
        Decision d = policy.route(c, t);
        while (d.reason().equals("explore")) {
            d = policy.route(c, t);
        }
        return d;
    }

    static double score(Decision d, String psp) {
        return d.candidates().stream().filter(c -> c.psp().equals(psp)).findFirst().orElseThrow().score();
    }

    // --- decayed stats ---

    @Test
    void observedStatsHalveEveryHalfLife() {
        ObservedStats stats = new ObservedStats(2, 60_000);
        stats.record(0, T0, true);
        stats.record(0, T0, false);
        stats.record(0, T0, false);

        assertThat(stats.successes(0, T0 + 60_000)).isCloseTo(0.5, within(1e-12));
        assertThat(stats.failures(0, T0 + 120_000)).isCloseTo(0.5, within(1e-12));
        assertThat(stats.successes(1, T0 + 120_000)).isZero();

        stats.record(0, T0 + 60_000, true);
        assertThat(stats.successes(0, T0 + 60_000)).isCloseTo(1.5, within(1e-12));
        assertThat(stats.successes(0, T0 + 120_000)).isCloseTo(0.75, within(1e-12));
    }
}
