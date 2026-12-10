package io.railguard.core.routing;

import static io.railguard.core.routing.BaselinePoliciesTest.PSPS;
import static io.railguard.core.routing.BaselinePoliciesTest.T0;
import static io.railguard.core.routing.BaselinePoliciesTest.TECH;
import static io.railguard.core.routing.BaselinePoliciesTest.ctx;
import static io.railguard.core.routing.BaselinePoliciesTest.seen;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import io.railguard.core.outcome.Outcome;
import io.railguard.core.payment.PaymentMethod;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Every baseline policy can be restricted to a subset of PSPs (the elimination wrapper relies on it):
 * all-eligible is exactly the unrestricted policy, a restricted decision only ever picks and lists
 * eligible PSPs, and its propensity is the probability of the choice under the restriction.
 */
class RestrictedRoutingTest {

    static final List<String> BANKS = List.of("bank-a", "bank-b");

    static Stream<Arguments> policies() {
        return Stream.of(
                Arguments.of("static", (Supplier<RoutingPolicy>) () -> new StaticPriority(PSPS)),
                Arguments.of("wrr", (Supplier<RoutingPolicy>) () -> new WeightedRoundRobin(PSPS,
                        new double[] {1, 2, 3, 4}, new SplittableRandom(7))),
                Arguments.of("swsr", (Supplier<RoutingPolicy>) () -> SlidingWindowSuccessRate.withDefaults(PSPS,
                        new SplittableRandom(7))),
                Arguments.of("ts", (Supplier<RoutingPolicy>) () -> new ThompsonSampling(PSPS, BANKS,
                        ThompsonSampling.Config.defaults(), new SplittableRandom(1), new SplittableRandom(2),
                        new SplittableRandom(3))));
    }

    /** Feeds both policies the same stream: psp-a fails a lot, the rest mostly succeed. */
    static void teach(RoutingPolicy policy, long t) {
        SplittableRandom rng = new SplittableRandom(11);
        for (int i = 0; i < 400; i++) {
            String psp = PSPS.get(rng.nextInt(PSPS.size()));
            double failRate = psp.equals("psp-a") ? 0.5 : 0.05;
            Outcome o = rng.nextDouble() < failRate ? TECH : Outcome.SUCCESS;
            policy.observe(seen(t + i, psp, PaymentMethod.UPI_INTENT, BANKS.get(rng.nextInt(2)), o));
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("policies")
    void allEligibleIsExactlyTheUnrestrictedPolicy(String name, Supplier<RoutingPolicy> make) {
        RoutingPolicy plain = make.get();
        RoutingPolicy restricted = make.get();
        teach(plain, T0);
        teach(restricted, T0);
        Set<String> all = new HashSet<>(PSPS);

        for (int i = 0; i < 500; i++) {
            long t = T0 + 1_000 + i;
            Decision a = plain.route(ctx(i, PaymentMethod.UPI_INTENT, "bank-a"), t);
            Decision b = restricted.route(ctx(i, PaymentMethod.UPI_INTENT, "bank-a"), t, all);
            assertThat(b).as(name + " decision " + i).isEqualTo(a);
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("policies")
    void restrictedDecisionsStayInsideTheEligibleSet(String name, Supplier<RoutingPolicy> make) {
        RoutingPolicy policy = make.get();
        teach(policy, T0);
        Set<String> eligible = Set.of("psp-b", "psp-d", "psp-unknown");

        for (int i = 0; i < 500; i++) {
            Decision d = policy.route(ctx(i, PaymentMethod.UPI_INTENT, "bank-b"), T0 + 1_000 + i, eligible);
            assertThat(d.chosenPsp()).isIn("psp-b", "psp-d");
            assertThat(d.candidates()).extracting(Decision.Candidate::psp).containsExactly("psp-b", "psp-d");
            assertThat(d.chosenIsCandidate()).isTrue();
            assertThat(d.propensity()).isGreaterThan(0).isLessThanOrEqualTo(1);
            assertThat(d.policy()).isEqualTo(name);
        }
    }

    /**
     * With the state frozen (same time, no new observations) every decision has the same law, so the
     * average logged propensity of decisions that chose p estimates P(p), as does p's frequency.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("policies")
    void propensityMatchesTheEmpiricalChoiceFrequency(String name, Supplier<RoutingPolicy> make) {
        RoutingPolicy policy = make.get();
        teach(policy, T0);
        Set<String> eligible = Set.of("psp-a", "psp-c", "psp-d");
        int n = 40_000;
        int[] chosen = new int[PSPS.size()];
        double[] loggedSum = new double[PSPS.size()];
        for (int i = 0; i < n; i++) {
            Decision d = policy.route(ctx(i, PaymentMethod.UPI_INTENT, "bank-a"), T0 + 1_000, eligible);
            int p = PSPS.indexOf(d.chosenPsp());
            chosen[p]++;
            loggedSum[p] += d.propensity();
        }

        assertThat(chosen[PSPS.indexOf("psp-b")]).isZero();
        for (int p = 0; p < PSPS.size(); p++) {
            if (chosen[p] > 0) {
                double frequency = (double) chosen[p] / n;
                assertThat(loggedSum[p] / chosen[p]).as(name + " " + PSPS.get(p)).isCloseTo(frequency,
                        within(0.02));
            }
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("policies")
    void noKnownEligiblePspIsRejected(String name, Supplier<RoutingPolicy> make) {
        RoutingPolicy policy = make.get();

        assertThatThrownBy(() -> policy.route(ctx(1, PaymentMethod.CARD, "bank-a"), T0, Set.of("psp-z")))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
