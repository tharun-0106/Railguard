package io.railguard.core.routing;

import static io.railguard.core.routing.BaselinePoliciesTest.PSPS;
import static io.railguard.core.routing.BaselinePoliciesTest.T0;
import static io.railguard.core.routing.BaselinePoliciesTest.ctx;
import static io.railguard.core.routing.ThompsonSamplingTest.BANKS;
import static io.railguard.core.routing.ThompsonSamplingTest.CONFIG;
import static io.railguard.core.routing.ThompsonSamplingTest.feed;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import io.railguard.core.outcome.Outcome;
import io.railguard.core.payment.PaymentMethod;
import java.util.Set;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

/** Thompson sampling with the κ · ĉₚ feedback-cost term (DESIGN §8.3). */
class FeedbackCostRoutingTest {

    static ThompsonSampling ts(long seed, CheckCostEstimator cost, double kappa) {
        return new ThompsonSampling(PSPS, BANKS, CONFIG, "ts-k", null, cost, kappa, new SplittableRandom(seed),
                new SplittableRandom(seed + 1), new SplittableRandom(seed + 2));
    }

    static CheckCostEstimator cost() {
        return new CheckCostEstimator(PSPS, BANKS, CheckCostEstimator.Config.defaults());
    }

    /** Equal quality everywhere; psp-a's attempts go pending half the time and need 3 checks each. */
    static void world(ThompsonSampling ts, CheckCostEstimator cost) {
        for (String psp : PSPS) {
            feed(ts, psp, PaymentMethod.UPI_INTENT, "bank-a", 950, 50, T0);
        }
        for (int i = 0; i < 1_000; i++) {
            ts.observe(CheckCostEstimatorTest.response(T0, "psp-a", "bank-a",
                    i % 2 == 0 ? Outcome.PENDING : Outcome.SUCCESS));
        }
        for (int i = 0; i < 1_500; i++) {
            cost.checkSent("psp-a", T0);
        }
    }

    @Test
    void kappaZeroDecidesExactlyLikeThompsonSampling() {
        CheckCostEstimator cost = cost();
        ThompsonSampling withCost = ts(5, cost, 0);
        ThompsonSampling plain = new ThompsonSampling(PSPS, BANKS, CONFIG, "ts-k", null, new SplittableRandom(5),
                new SplittableRandom(6), new SplittableRandom(7));
        world(withCost, cost);
        world(plain, cost());
        for (int i = 0; i < 200; i++) {
            assertThat(withCost.route(ctx(i, PaymentMethod.UPI_INTENT, "bank-a"), T0))
                    .isEqualTo(plain.route(ctx(i, PaymentMethod.UPI_INTENT, "bank-a"), T0));
        }
        assertThat(withCost.kappa()).isZero();
    }

    @Test
    void costlyPspIsAvoidedAndItsScoreCarriesThePenalty() {
        CheckCostEstimator cost = cost();
        ThompsonSampling ts = ts(9, cost, 1.0);
        world(ts, cost);
        double penalty = cost.cost("psp-a", "bank-a", T0);
        assertThat(penalty).isGreaterThan(0.5); // ≈ 0.5 pending × ≈ 3 checks

        int chosenA = 0;
        for (int i = 0; i < 500; i++) {
            Decision d = ts.route(ctx(i, PaymentMethod.UPI_INTENT, "bank-a"), T0);
            if (d.chosenPsp().equals("psp-a")) {
                chosenA++;
            }
            double scoreA = d.candidates().stream().filter(c -> c.psp().equals("psp-a")).findFirst().orElseThrow()
                    .score();
            assertThat(scoreA).isLessThan(0.5); // a posterior draw near 0.95 minus the penalty
        }
        // only γ-exploration reaches psp-a: about γ / K = 0.5% of decisions
        assertThat(chosenA).isLessThan(15);
    }

    @Test
    void propensityMatchesThePenalisedChoiceFrequency() {
        // a penalty small enough that the cheap and the costly PSP still compete
        CheckCostEstimator cost = cost();
        ThompsonSampling ts = ts(11, cost, 0.02);
        for (String psp : PSPS) {
            feed(ts, psp, PaymentMethod.UPI_INTENT, "bank-a", 95, 5, T0);
        }
        // pending responses carry no reward, so quality stays equal; one check each
        for (int i = 0; i < 300; i++) {
            ts.observe(CheckCostEstimatorTest.response(T0, "psp-a", "bank-a", Outcome.PENDING));
            cost.checkSent("psp-a", T0);
        }
        int n = 20_000;
        double[] propensitySum = new double[PSPS.size()];
        int[] chosen = new int[PSPS.size()];
        for (int i = 0; i < n; i++) {
            Decision d = ts.route(ctx(i, PaymentMethod.UPI_INTENT, "bank-a"), T0);
            int p = PSPS.indexOf(d.chosenPsp());
            chosen[p]++;
            propensitySum[p] += d.propensity();
        }
        for (int p = 0; p < PSPS.size(); p++) {
            if (chosen[p] > 200) {
                assertThat(propensitySum[p] / chosen[p]).as(PSPS.get(p))
                        .isCloseTo((double) chosen[p] / n, within(0.03));
            }
        }
        assertThat(chosen[0]).isLessThan(chosen[1]); // psp-a pays its penalty
    }

    @Test
    void restrictedRoutingAppliesThePenaltyToEligiblePsps() {
        CheckCostEstimator cost = cost();
        ThompsonSampling ts = ts(13, cost, 1.0);
        world(ts, cost);
        Decision d = ts.route(ctx(1, PaymentMethod.UPI_INTENT, "bank-a"), T0, Set.of("psp-a", "psp-b"));
        assertThat(d.candidates()).hasSize(2);
        assertThat(d.propensity()).isGreaterThan(0).isLessThanOrEqualTo(1);
    }

    @Test
    void rejectsBadKappaAndMismatchedEstimator() {
        assertThatThrownBy(() -> ts(1, cost(), -0.1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ts(1, null, 0.5)).isInstanceOf(NullPointerException.class);
        CheckCostEstimator other = new CheckCostEstimator(PSPS, java.util.List.of("bank-z"),
                CheckCostEstimator.Config.defaults());
        assertThatThrownBy(() -> ts(1, other, 0.5)).isInstanceOf(IllegalArgumentException.class);
    }
}
