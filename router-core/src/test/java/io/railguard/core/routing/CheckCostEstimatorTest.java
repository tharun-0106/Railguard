package io.railguard.core.routing;

import static io.railguard.core.routing.BaselinePoliciesTest.PSPS;
import static io.railguard.core.routing.BaselinePoliciesTest.T0;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import io.railguard.core.outcome.Outcome;
import io.railguard.core.payment.PaymentMethod;
import java.util.List;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.IntRange;
import org.junit.jupiter.api.Test;

class CheckCostEstimatorTest {

    static final List<String> BANKS = List.of("bank-a", "bank-b");

    static CheckCostEstimator estimator() {
        return new CheckCostEstimator(PSPS, BANKS, CheckCostEstimator.Config.defaults());
    }

    static ObservedOutcome response(long t, String psp, String bank, Outcome o) {
        return new ObservedOutcome(t, ObservedOutcome.Source.RESPONSE, 1, 1, psp, bank, PaymentMethod.UPI_INTENT, o);
    }

    static void feed(CheckCostEstimator e, String psp, String bank, int indeterminate, int fin, long t) {
        for (int i = 0; i < indeterminate; i++) {
            e.observe(response(t, psp, bank, Outcome.PENDING));
        }
        for (int i = 0; i < fin; i++) {
            e.observe(response(t, psp, bank, Outcome.SUCCESS));
        }
    }

    @Test
    void withoutDataTheCostIsThePrior() {
        CheckCostEstimator e = estimator();
        // r̂ = 2%, k̂ = 1 check
        assertThat(e.cost("psp-a", "bank-a", T0)).isCloseTo(0.02, within(1e-12));
        assertThat(e.cost("psp-a", "unknown-bank", T0)).isCloseTo(0.02, within(1e-12));
    }

    @Test
    void indeterminateRatePoolsBankTowardPsp() {
        CheckCostEstimator e = estimator();
        feed(e, "psp-b", "bank-a", 300, 700, T0);
        // PSP level: (300 + 50·0.02) / (1000 + 50)
        double psp = 301.0 / 1050;
        assertThat(e.indeterminateRate(1, null, T0)).isCloseTo(psp, within(1e-12));
        assertThat(e.indeterminateRate(1, 0, T0)).isCloseTo((300 + 10 * psp) / (1000 + 10), within(1e-12));
        // bank-b has no data of its own: it takes the PSP-level rate
        assertThat(e.indeterminateRate(1, 1, T0)).isCloseTo(psp, within(1e-12));
        // other PSPs are untouched
        assertThat(e.cost("psp-a", "bank-a", T0)).isCloseTo(0.02, within(1e-12));
    }

    @Test
    void checksPerIndeterminateCountsChecksSent() {
        CheckCostEstimator e = estimator();
        feed(e, "psp-c", "bank-a", 80, 0, T0);
        for (int i = 0; i < 200; i++) {
            e.checkSent("psp-c", T0);
        }
        // (200 + 20·1) / (80 + 20)
        assertThat(e.checksPerIndeterminate(2, T0)).isCloseTo(2.2, within(1e-12));
        e.checkSent("unknown", T0); // ignored
    }

    @Test
    void onlyResponsesCountTowardTheRate() {
        CheckCostEstimator e = estimator();
        e.observe(new ObservedOutcome(T0, ObservedOutcome.Source.WEBHOOK, 1, 1, "psp-a", "bank-a",
                PaymentMethod.UPI_INTENT, Outcome.SUCCESS));
        e.observe(new ObservedOutcome(T0, ObservedOutcome.Source.STATUS_CHECK, 1, 1, "psp-a", "bank-a",
                PaymentMethod.UPI_INTENT, Outcome.SUCCESS));
        assertThat(e.cost("psp-a", "bank-a", T0)).isCloseTo(0.02, within(1e-12));
    }

    @Test
    void evidenceDecaysTowardThePrior() {
        CheckCostEstimator e = estimator();
        feed(e, "psp-a", "bank-a", 500, 500, T0);
        double fresh = e.indeterminateRate(0, null, T0);
        double later = e.indeterminateRate(0, null, T0 + 15 * 60_000L);
        double much = e.indeterminateRate(0, null, T0 + 24 * 3_600_000L);
        assertThat(later).isLessThan(fresh).isGreaterThan(0.02);
        assertThat(much).isCloseTo(0.02, within(1e-6));
    }

    @Test
    void rejectsBadConfigAndUnknownPsp() {
        assertThatThrownBy(() -> new CheckCostEstimator.Config(0, 0.02, 50, 10, 1, 1, 20))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CheckCostEstimator.Config(1, 1.5, 50, 10, 1, 1, 20))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> estimator().cost("psp-x", "bank-a", T0)).isInstanceOf(IllegalArgumentException.class);
    }

    @Property(tries = 300)
    void costIsFiniteNonNegativeAndRisesWithIndeterminateShare(@ForAll @IntRange(max = 400) int indeterminate,
            @ForAll @IntRange(max = 400) int fin, @ForAll @IntRange(max = 400) int checks) {
        CheckCostEstimator e = estimator();
        feed(e, "psp-d", "bank-b", indeterminate, fin, T0);
        for (int i = 0; i < checks; i++) {
            e.checkSent("psp-d", T0 + 1);
        }
        double c = e.cost("psp-d", "bank-b", T0 + 1);
        assertThat(c).isFinite().isGreaterThanOrEqualTo(0);
        double rate = e.indeterminateRate(3, 1, T0 + 1);
        assertThat(rate).isBetween(0.0, 1.0);
        feed(e, "psp-d", "bank-b", 50, 0, T0 + 1);
        assertThat(e.indeterminateRate(3, 1, T0 + 1)).isGreaterThan(rate);
    }
}
