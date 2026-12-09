package io.railguard.sim.world;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import io.railguard.core.outcome.DeclineCode.Network;
import io.railguard.core.outcome.Outcome;
import io.railguard.core.payment.PaymentMethod;
import io.railguard.sim.scenario.Scenario;
import io.railguard.sim.scenario.TestScenarios;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class OutcomeModelTest {

    private static final int N = 400_000;
    private final Scenario scenario = TestScenarios.baseline();
    private final OutcomeModel model = new OutcomeModel(scenario);
    private final SplittableRandom rng = new SplittableRandom(11);

    /** Shares of [timeout, business, technical (psp), technical (bank), pending, success]. */
    private double[] shares(int psp, int bank, int method, int band, boolean peak, boolean overloaded) {
        long[] counts = new long[6];
        for (int i = 0; i < N; i++) {
            Outcome o = model.sampleResponse(psp, bank, method, band, peak, overloaded, rng);
            int k = switch (o) {
                case Outcome.Timeout t -> 0;
                case Outcome.BusinessDecline d -> 1;
                case Outcome.TechnicalDecline d -> d.code().network() == Network.PSP ? 2 : 3;
                case Outcome.Pending p -> 4;
                case Outcome.Success s -> 5;
            };
            counts[k]++;
        }
        double[] shares = new double[6];
        for (int k = 0; k < 6; k++) {
            shares[k] = counts[k] / (double) N;
        }
        return shares;
    }

    private static org.assertj.core.data.Offset<Double> tol(double p) {
        return within(5 * Math.sqrt(p * (1 - p) / N) + 1e-9);
    }

    @ParameterizedTest(name = "psp {0}, bank {1}, method {2}, band {3}")
    @CsvSource({"0, 0, 0, 0", "2, 7, 1, 2", "3, 6, 2, 1", "1, 3, 3, 1"})
    void responseRatesMatchTheScenario(int psp, int bank, int method, int band) {
        double[] s = shares(psp, bank, method, band, false, false);
        Scenario.PspSpec p = scenario.psps().get(psp);
        Scenario.BankSpec b = scenario.banks().get(bank);
        Scenario.MethodSpec m = scenario.methods().get(method);

        double timeout = p.timeoutRate();
        double business = m.businessDeclineRate() * scenario.amountBands().get(band).businessDeclineMultiplier();
        double pspTech = p.techDeclineRate().get(m.method());
        double bankTech = b.techDeclineRate();
        double pending = b.pendingRate() * m.pendingMultiplier() * p.pendingMultiplier();

        assertThat(s[0]).isCloseTo(timeout, tol(timeout));
        assertThat(s[1]).isCloseTo(business, tol(business));
        assertThat(s[2]).isCloseTo(pspTech, tol(pspTech));
        assertThat(s[3]).isCloseTo(bankTech, tol(bankTech));
        assertThat(s[4]).isCloseTo(pending, tol(pending));
    }

    @Test
    void peakRaisesPspTechnicalDeclinesOnly() {
        double[] off = shares(0, 0, 0, 0, false, false);
        double[] on = shares(0, 0, 0, 0, true, false);

        double expected = scenario.psps().get(0).techDeclineRate().get(PaymentMethod.UPI_INTENT)
                * scenario.outcomes().peakTechDeclineMultiplier();
        assertThat(on[2]).isCloseTo(expected, tol(expected));
        assertThat(on[3]).isCloseTo(off[3], tol(off[3]));
    }

    @Test
    void overloadRaisesBankTechnicalDeclinesAndTimeouts() {
        double[] on = shares(0, 7, 0, 0, false, true);

        double bankTech = scenario.banks().get(7).techDeclineRate() * scenario.statusApiOverload().techDeclineMultiplier();
        double timeout = scenario.psps().get(0).timeoutRate() + scenario.statusApiOverload().timeoutRateAdd();
        assertThat(on[3]).isCloseTo(bankTech, tol(bankTech));
        assertThat(on[0]).isCloseTo(timeout, tol(timeout));
    }

    @Test
    void declineCodesMatchTheirCategoryAndNetwork() {
        for (int method = 0; method < scenario.methods().size(); method++) {
            Network network = scenario.methods().get(method).method().network();
            for (int i = 0; i < 50_000; i++) {
                Outcome o = model.sampleResponse(1, 7, method, 2, true, true, rng);
                if (o instanceof Outcome.BusinessDecline d) {
                    assertThat(d.code().network()).isEqualTo(network);
                } else if (o instanceof Outcome.TechnicalDecline d) {
                    assertThat(d.code().network()).isIn(network, Network.PSP);
                }
            }
        }
    }

    @Test
    void pendingAndTimeoutTrueOutcomesFollowTheirSuccessProbabilities() {
        int bank = 7;
        long pendingSuccess = 0;
        long timeoutSuccess = 0;
        for (int i = 0; i < N; i++) {
            Outcome p = model.sampleTrueOutcome(Outcome.PENDING, bank, 0, rng);
            Outcome t = model.sampleTrueOutcome(Outcome.TIMEOUT, bank, 0, rng);
            assertThat(p.isFinal()).isTrue();
            assertThat(t.isFinal()).isTrue();
            assertThat(p).isInstanceOfAny(Outcome.Success.class, Outcome.TechnicalDecline.class);
            pendingSuccess += p instanceof Outcome.Success ? 1 : 0;
            timeoutSuccess += t instanceof Outcome.Success ? 1 : 0;
        }

        double ps = scenario.banks().get(bank).pendingSuccessProbability();
        double ts = scenario.outcomes().timeoutTrueSuccessProbability();
        assertThat(pendingSuccess / (double) N).isCloseTo(ps, tol(ps));
        assertThat(timeoutSuccess / (double) N).isCloseTo(ts, tol(ts));
        assertThatThrownBy(() -> model.sampleTrueOutcome(Outcome.SUCCESS, bank, 0, rng))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void latencyStaysBelowTheTimeout() {
        for (int i = 0; i < 100_000; i++) {
            assertThat(model.sampleLatency(2, rng)).isBetween(1L, model.timeoutMs(2) - 1);
        }
    }
}
