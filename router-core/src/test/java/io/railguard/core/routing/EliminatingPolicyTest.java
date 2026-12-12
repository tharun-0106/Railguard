package io.railguard.core.routing;

import static io.railguard.core.routing.BaselinePoliciesTest.PSPS;
import static io.railguard.core.routing.BaselinePoliciesTest.T0;
import static io.railguard.core.routing.BaselinePoliciesTest.ctx;
import static io.railguard.core.routing.BaselinePoliciesTest.seen;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import io.railguard.core.health.HealthDetector;
import io.railguard.core.health.HealthState;
import io.railguard.core.outcome.Outcome;
import io.railguard.core.payment.PaymentMethod;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

class EliminatingPolicyTest {

    static final double RHO = 0.05;

    /** A detector whose states the test sets; it records what it observes. */
    static final class StubDetector implements HealthDetector {
        final Map<String, HealthState> states = new HashMap<>();
        final Map<String, Long> coolUntil = new HashMap<>();
        final List<ObservedOutcome> seen = new ArrayList<>();

        void set(String psp, HealthState s, long coolingUntil) {
            states.put(psp, s);
            coolUntil.put(psp, coolingUntil);
        }

        @Override
        public void observe(ObservedOutcome outcome) {
            seen.add(outcome);
        }

        @Override
        public HealthState state(String psp, String bank) {
            return states.getOrDefault(psp, HealthState.HEALTHY);
        }

        @Override
        public boolean probeable(String psp, String bank, long nowMillis) {
            return state(psp, bank) != HealthState.DOWN || nowMillis >= coolUntil.getOrDefault(psp, 0L);
        }

        @Override
        public double suspicion(String psp, String bank) {
            return state(psp, bank) == HealthState.HEALTHY ? 0 : 1;
        }
    }

    final StubDetector detector = new StubDetector();

    static ThompsonSampling ts() {
        return new ThompsonSampling(PSPS, List.of("bank-a"), ThompsonSampling.Config.defaults(),
                new SplittableRandom(1), new SplittableRandom(2), new SplittableRandom(3));
    }

    EliminatingPolicy wrap(RoutingPolicy base) {
        return new EliminatingPolicy(base, detector, PSPS, RHO, new SplittableRandom(9));
    }

    @Test
    void withEveryPspHealthyItIsTheWrappedPolicyRenamed() {
        ThompsonSampling plain = ts();
        EliminatingPolicy wrapped = wrap(ts());

        for (int i = 0; i < 300; i++) {
            Decision a = plain.route(ctx(i, PaymentMethod.UPI_INTENT, "bank-a"), T0 + i);
            Decision b = wrapped.route(ctx(i, PaymentMethod.UPI_INTENT, "bank-a"), T0 + i);
            assertThat(b.policy()).isEqualTo("ts-elim");
            assertThat(b.chosenPsp()).isEqualTo(a.chosenPsp());
            assertThat(b.propensity()).isEqualTo(a.propensity());
            assertThat(b.candidates()).isEqualTo(a.candidates());
        }
    }

    @Test
    void aDownPspInItsCooldownIsNeverChosen() {
        EliminatingPolicy policy = wrap(new StaticPriority(PSPS));
        detector.set("psp-a", HealthState.DOWN, T0 + 300_000);

        for (int i = 0; i < 5_000; i++) {
            Decision d = policy.route(ctx(i, PaymentMethod.CARD, "bank-a"), T0 + i);
            assertThat(d.chosenPsp()).isEqualTo("psp-b");
            assertThat(d.propensity()).isEqualTo(1.0);
            assertThat(d.candidates()).extracting(Decision.Candidate::psp).doesNotContain("psp-a");
            assertThat(d.reason()).contains("excluded [psp-a]");
        }
    }

    @Test
    void degradedAndCooledDownPspsGetAboutTheProbeShareWithExactPropensities() {
        EliminatingPolicy policy = wrap(new StaticPriority(PSPS));
        detector.set("psp-a", HealthState.DEGRADED, 0);
        detector.set("psp-c", HealthState.DOWN, T0); // cool-down over
        int n = 100_000;
        Map<String, Integer> chosen = new HashMap<>();
        Map<String, Double> logged = new HashMap<>();
        for (int i = 0; i < n; i++) {
            Decision d = policy.route(ctx(i, PaymentMethod.CARD, "bank-a"), T0 + i);
            chosen.merge(d.chosenPsp(), 1, Integer::sum);
            logged.put(d.chosenPsp(), d.propensity());
            assertThat(d.chosenIsCandidate()).isTrue();
        }

        assertThat(chosen.get("psp-a") / (double) n).isCloseTo(RHO, within(0.004));
        assertThat(chosen.get("psp-c") / (double) n).isCloseTo(RHO, within(0.004));
        assertThat(chosen.get("psp-b") / (double) n).isCloseTo(1 - 2 * RHO, within(0.005));
        assertThat(chosen).doesNotContainKey("psp-d");
        assertThat(logged.get("psp-a")).isEqualTo(RHO);
        assertThat(logged.get("psp-c")).isEqualTo(RHO);
        assertThat(logged.get("psp-b")).isCloseTo(1 - 2 * RHO, within(1e-12));
    }

    @Test
    void withNoHealthyPspItRoutesAmongTheProbeablePspsThenAmongAll() {
        EliminatingPolicy policy = wrap(new StaticPriority(PSPS));
        detector.set("psp-a", HealthState.DOWN, T0 + 1_000_000);
        detector.set("psp-b", HealthState.DOWN, T0 + 1_000_000);
        detector.set("psp-c", HealthState.DEGRADED, 0);
        detector.set("psp-d", HealthState.DOWN, T0 + 1_000_000);

        Decision d = policy.route(ctx(1, PaymentMethod.CARD, "bank-a"), T0);
        assertThat(d.chosenPsp()).isEqualTo("psp-c");
        assertThat(d.propensity()).isEqualTo(1.0);
        assertThat(d.reason()).contains("no PSP healthy");

        detector.set("psp-c", HealthState.DOWN, T0 + 1_000_000);
        Decision all = policy.route(ctx(2, PaymentMethod.CARD, "bank-a"), T0);
        assertThat(all.chosenPsp()).isEqualTo("psp-a");
        assertThat(all.reason()).contains("no PSP healthy or probeable");
    }

    @Test
    void anOuterRestrictionIsRespected() {
        EliminatingPolicy policy = wrap(new StaticPriority(PSPS));
        detector.set("psp-b", HealthState.DEGRADED, 0);

        for (int i = 0; i < 2_000; i++) {
            Decision d = policy.route(ctx(i, PaymentMethod.CARD, "bank-a"), T0, Set.of("psp-b", "psp-d"));
            assertThat(d.chosenPsp()).isIn("psp-b", "psp-d");
            assertThat(d.candidates()).extracting(Decision.Candidate::psp).containsExactly("psp-d", "psp-b");
        }
        assertThatThrownBy(() -> policy.route(ctx(1, PaymentMethod.CARD, "bank-a"), T0, Set.of("psp-z")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void observationsGoToTheDetectorAndTheWrappedPolicy() {
        ThompsonSampling plain = ts();
        EliminatingPolicy wrapped = wrap(ts());
        for (int i = 0; i < 50; i++) {
            ObservedOutcome o = seen(T0 + i, "psp-a", PaymentMethod.UPI_INTENT, "bank-a", Outcome.SUCCESS);
            plain.observe(o);
            wrapped.observe(o);
        }

        assertThat(detector.seen).hasSize(50);
        assertThat(wrapped.route(ctx(1, PaymentMethod.UPI_INTENT, "bank-a"), T0 + 100).chosenPsp())
                .isEqualTo(plain.route(ctx(1, PaymentMethod.UPI_INTENT, "bank-a"), T0 + 100).chosenPsp());
    }

    @Test
    void probeShareMustLeaveRoomForHealthyTraffic() {
        assertThatThrownBy(() -> new EliminatingPolicy(new StaticPriority(PSPS), detector, PSPS, 0.34,
                new SplittableRandom(1))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EliminatingPolicy(new StaticPriority(PSPS), detector, PSPS, 0,
                new SplittableRandom(1))).isInstanceOf(IllegalArgumentException.class);
    }
}
