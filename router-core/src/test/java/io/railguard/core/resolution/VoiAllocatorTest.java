package io.railguard.core.resolution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import io.railguard.core.health.HealthDetector;
import io.railguard.core.health.HealthState;
import io.railguard.core.outcome.Outcome;
import io.railguard.core.payment.PaymentMethod;
import io.railguard.core.posterior.ResolutionSurvival;
import io.railguard.core.posterior.ResolutionSurvival.Kind;
import io.railguard.core.routing.ObservedOutcome;
import io.railguard.core.routing.SegmentPosterior;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class VoiAllocatorTest {

    static final List<String> PSPS = List.of("psp-a", "psp-b");
    static final List<String> BANKS = List.of("bank-a", "bank-b");
    static final long T0 = 1_756_713_600_000L;

    /** A posterior the test sets: Beta(α, β) per PSP, the same for every segment. */
    static final class FixedPosterior implements SegmentPosterior {
        final double[] alpha;
        final double[] beta;

        FixedPosterior(double[] alpha, double[] beta) {
            this.alpha = alpha;
            this.beta = beta;
        }

        @Override
        public List<String> psps() {
            return PSPS;
        }

        @Override
        public void posterior(PaymentMethod method, String bank, long nowMillis, double[] a, double[] b) {
            System.arraycopy(alpha, 0, a, 0, alpha.length);
            System.arraycopy(beta, 0, b, 0, beta.length);
        }
    }

    /** Suspicion per PSP as set by the test. */
    static final class Suspicion implements HealthDetector {
        final Map<String, Double> values = new HashMap<>();

        @Override
        public void observe(ObservedOutcome outcome) {}

        @Override
        public HealthState state(String psp, String bank) {
            return HealthState.HEALTHY;
        }

        @Override
        public boolean probeable(String psp, String bank, long nowMillis) {
            return true;
        }

        @Override
        public double suspicion(String psp, String bank) {
            return values.getOrDefault(psp, 0.0);
        }
    }

    final Suspicion suspicion = new Suspicion();

    VoiAllocator allocator(VoiAllocator.Config config, SegmentPosterior posterior, long seed) {
        return new VoiAllocator(config, posterior, suspicion, BANKS, ResolutionSurvival.Config.defaults(), 3,
                new SplittableRandom(seed));
    }

    VoiAllocator allocator(VoiAllocator.Config config) {
        return allocator(config, new FixedPosterior(new double[] {50, 50}, new double[] {5, 5}), 7);
    }

    static PendingAttempt attempt(long id, String psp, long created) {
        return new PendingAttempt(id, id, psp, "bank-a", PaymentMethod.UPI_COLLECT, Kind.PENDING, created,
                created + 2_000);
    }

    static CheckCandidate fresh(long id, String psp, long created) {
        return new CheckCandidate(attempt(id, psp, created), 0, CheckCandidate.NEVER, 3);
    }

    @ParameterizedTest(name = "age {0} ms, {1} checks left -> U = {2}")
    @CsvSource({
        "0, 3, 0.5",
        "300000, 3, 0.75",
        "599999, 3, 0.9999991666666667",
        "600000, 3, 0.5", // the customer has stopped waiting
        "7200000, 3, 0.5",
        "300000, 2, 0.5",
        "300000, 1, 0.25",
    })
    void urgencyRisesTowardTheSlaWhileTheCustomerWaitsAndScalesWithChecksLeft(long age, int left, double expected) {
        VoiAllocator voi = allocator(VoiAllocator.Config.defaults());
        CheckCandidate c = new CheckCandidate(attempt(1, "psp-a", T0), 3 - left, left == 3 ? CheckCandidate.NEVER : T0,
                left);
        assertThat(voi.urgency(c, T0 + age)).isCloseTo(expected, within(1e-12));
    }

    @ParameterizedTest(name = "Beta({0}, {1})")
    @CsvSource({"1, 1", "2, 8", "50, 5", "0.5, 0.5", "1000, 10", "3.7, 91.2"})
    void varianceReductionIsTheVarianceOfThePosteriorMean(double a, double b) {
        // law of total variance: the expected drop is Var(E[θ | y]) = Var(a, b) / (a + b + 1)
        assertThat(VoiAllocator.varianceReduction(a, b))
                .isCloseTo(VoiAllocator.variance(a, b) / (a + b + 1), within(1e-15));
    }

    @Test
    void relevanceIsNearOneForAClearlyBestPspAndNearZeroForAClearlyWorstOne() {
        VoiAllocator voi = allocator(VoiAllocator.Config.defaults(),
                new FixedPosterior(new double[] {990, 10}, new double[] {10, 990}), 3);
        double[] value = voi.segmentValue(PaymentMethod.UPI_COLLECT, "bank-a", T0);
        assertThat(value[0]).isCloseTo(VoiAllocator.varianceReduction(990, 10), within(1e-15));
        assertThat(value[1]).isZero();
    }

    @Test
    void segmentValuesAreCachedForTheRefreshPeriod() {
        FixedPosterior posterior = new FixedPosterior(new double[] {20, 20}, new double[] {20, 20});
        VoiAllocator voi = allocator(VoiAllocator.Config.defaults(), posterior, 3);
        double[] first = voi.segmentValue(PaymentMethod.UPI_COLLECT, "bank-a", T0);
        posterior.alpha[0] = 1;
        assertThat(voi.segmentValue(PaymentMethod.UPI_COLLECT, "bank-a", T0 + 4_999)).isSameAs(first);
        assertThat(voi.segmentValue(PaymentMethod.UPI_COLLECT, "bank-a", T0 + 5_000)).isNotSameAs(first);
    }

    @Test
    void suspicionRaisesTheScoreOfOtherwiseEqualCandidates() {
        VoiAllocator voi = allocator(VoiAllocator.Config.defaults(),
                new FixedPosterior(new double[] {50, 50}, new double[] {5, 5}), 3);
        suspicion.values.put("psp-b", 1.0);
        List<CheckCandidate> candidates = List.of(fresh(1, "psp-a", T0), fresh(2, "psp-b", T0));
        double[] scores = new double[2];
        voi.score(candidates, T0 + 120_000, scores);
        assertThat(scores[1]).isGreaterThan(scores[0]);
    }

    @Test
    void urgencyOnlyScoresAreUrgencyAndDrawNothing() {
        SplittableRandom rng = new SplittableRandom(11);
        VoiAllocator voi = new VoiAllocator(VoiAllocator.Config.urgencyOnly(),
                new FixedPosterior(new double[] {50, 50}, new double[] {5, 5}), suspicion, BANKS,
                ResolutionSurvival.Config.defaults(), 3, rng);
        suspicion.values.put("psp-b", 1.0);
        List<CheckCandidate> candidates = List.of(fresh(1, "psp-a", T0), fresh(2, "psp-b", T0 - 200_000));
        double[] scores = new double[2];
        voi.score(candidates, T0 + 120_000, scores);
        assertThat(scores[0]).isEqualTo(voi.urgency(candidates.get(0), T0 + 120_000));
        assertThat(scores[1]).isEqualTo(voi.urgency(candidates.get(1), T0 + 120_000));
        assertThat(rng.nextLong()).isEqualTo(new SplittableRandom(11).nextLong());
        assertThat(voi.name()).isEqualTo(VoiAllocator.URGENCY_ONLY_NAME);
        assertThat(allocator(VoiAllocator.Config.defaults()).name()).isEqualTo(VoiAllocator.NAME);
    }

    @Test
    void resolvedProbabilityFollowsTheObservedSurvival() {
        VoiAllocator voi = allocator(VoiAllocator.Config.defaults());
        // history: 200 attempts on psp-a / bank-a all learned within 20 s of their response
        long t = T0;
        for (long id = 100; id < 300; id++) {
            PendingAttempt a = attempt(id, "psp-a", t);
            voi.opened(a, a.respondedAt());
            voi.resolved(id, Outcome.SUCCESS, a.respondedAt() + 20_000);
            t += 25_000;
        }
        PendingAttempt open = attempt(1, "psp-a", t);
        voi.opened(open, open.respondedAt());
        long now = open.respondedAt() + 60_000;
        voi.score(List.of(new CheckCandidate(open, 0, CheckCandidate.NEVER, 3)), now, new double[1]); // refreshes

        double never = voi.resolvedProbability(new CheckCandidate(open, 0, CheckCandidate.NEVER, 3), now);
        double justChecked = voi.resolvedProbability(new CheckCandidate(open, 1, now, 2), now);
        double checkedEarlier = voi.resolvedProbability(new CheckCandidate(open, 1, open.respondedAt() + 30_000, 2),
                now);
        assertThat(never).isGreaterThan(0.9).isLessThanOrEqualTo(1);
        assertThat(justChecked).isZero();
        assertThat(checkedEarlier).isBetween(0.0, never);
    }

    @Test
    void sameSeedSameScores() {
        List<CheckCandidate> candidates = List.of(fresh(1, "psp-a", T0), fresh(2, "psp-b", T0 - 50_000),
                new CheckCandidate(attempt(3, "psp-a", T0 - 900_000), 1, T0 - 300_000, 2));
        double[] a = new double[3];
        double[] b = new double[3];
        FixedPosterior posterior = new FixedPosterior(new double[] {30, 28}, new double[] {4, 5});
        allocator(VoiAllocator.Config.defaults(), posterior, 5).score(candidates, T0 + 120_000, a);
        allocator(VoiAllocator.Config.defaults(), posterior, 5).score(candidates, T0 + 120_000, b);
        assertThat(a).containsExactly(b);
        for (double s : a) {
            assertThat(s).isBetween(0.0, 2.0);
        }
    }

    @Test
    void rejectsZeroWeightsAndBadParameters() {
        assertThatThrownBy(() -> new VoiAllocator.Config(0, 0, 600_000, 0.01, 64, 5_000))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new VoiAllocator.Config(1, 1, 0, 0.01, 64, 5_000))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new VoiAllocator.Config(1, 1, 600_000, 1, 64, 5_000))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
