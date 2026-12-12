package io.railguard.core.health;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.railguard.core.outcome.DeclineCodes;
import io.railguard.core.outcome.Outcome;
import io.railguard.core.payment.PaymentMethod;
import io.railguard.core.routing.ObservedOutcome;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class CusumDetectorTest {

    static final List<String> PSPS = List.of("psp-a", "psp-b");
    static final List<String> BANKS = List.of("bank-a", "bank-b");
    static final long T0 = 1_756_684_800_000L;
    static final Outcome TECH = new Outcome.TechnicalDecline(DeclineCodes.UPI_DEBIT_FAILED);
    static final Outcome BUSINESS = new Outcome.BusinessDecline(DeclineCodes.UPI_INSUFFICIENT_FUNDS);
    static final CusumDetector.Config CONFIG = CusumDetector.Config.of(0.05, 8);

    final List<HealthTransition> transitions = new ArrayList<>();

    CusumDetector detector() {
        return new CusumDetector(PSPS, BANKS, CONFIG, transitions::add);
    }

    static ObservedOutcome response(long t, long attempt, String psp, String bank, Outcome outcome) {
        return new ObservedOutcome(t, ObservedOutcome.Source.RESPONSE, attempt, attempt, psp, bank,
                PaymentMethod.UPI_INTENT, outcome);
    }

    static ObservedOutcome webhook(long t, long attempt, String psp, String bank, Outcome outcome) {
        return new ObservedOutcome(t, ObservedOutcome.Source.WEBHOOK, attempt, attempt, psp, bank,
                PaymentMethod.UPI_INTENT, outcome);
    }

    /** {@code n} responses, one every {@code stepMs}, failing with probability {@code rate}; returns the end time. */
    static long feed(CusumDetector d, SplittableRandom rng, long t, int n, long stepMs, String psp, String bank,
            double rate) {
        for (int i = 0; i < n; i++) {
            t += stepMs;
            d.observe(response(t, t, psp, bank, rng.nextDouble() < rate ? TECH : Outcome.SUCCESS));
        }
        return t;
    }

    @Test
    void aStationaryLowFailureRateStaysHealthy() {
        CusumDetector d = detector();
        SplittableRandom rng = new SplittableRandom(1);

        feed(d, rng, T0, 50_000, 100, "psp-a", "bank-a", 0.003);

        assertThat(transitions).isEmpty();
        assertThat(d.state("psp-a", "bank-a")).isEqualTo(HealthState.HEALTHY);
    }

    @ParameterizedTest(name = "failure rate {0} -> alarm within {1} attempts")
    @CsvSource({"0.30, 40", "0.50, 25", "1.00, 10"})
    void aStepUpInFailuresRaisesAnAlarmQuickly(double rate, int within) {
        CusumDetector d = detector();
        SplittableRandom rng = new SplittableRandom(2);
        long t = feed(d, rng, T0, 5_000, 100, "psp-a", "bank-a", 0.003);
        assertThat(transitions).isEmpty();

        feed(d, rng, t, within, 100, "psp-a", "bank-a", rate);

        assertThat(transitions).isNotEmpty();
        assertThat(transitions.getFirst().isAlarm()).isTrue();
        assertThat(transitions.getFirst().psp()).isEqualTo("psp-a");
        assertThat(d.state("psp-a", "bank-a")).isNotEqualTo(HealthState.HEALTHY);
        assertThat(d.state("psp-b", "bank-a")).isEqualTo(HealthState.HEALTHY);
    }

    @Test
    void aSustainedOutageEscalatesToDownThenRecoversOnlyAfterTheCooldown() {
        CusumDetector d = detector();
        SplittableRandom rng = new SplittableRandom(3);
        long t = feed(d, rng, T0, 5_000, 100, "psp-a", "bank-a", 0.003);
        t = feed(d, rng, t, 40, 100, "psp-a", "bank-a", 1.0);
        assertThat(d.pspState("psp-a")).isEqualTo(HealthState.DOWN);
        long downAt = transitions.stream().filter(x -> x.bank() == null && x.to() == HealthState.DOWN)
                .findFirst().orElseThrow().timeMillis();

        // healthy again at once, but evidence comes in fast: no recovery before the 5-min cool-down
        t = feed(d, rng, t, 5_000, 100, "psp-a", "bank-a", 0.0);

        HealthTransition recovered = transitions.stream()
                .filter(x -> x.bank() == null && x.to() == HealthState.HEALTHY).findFirst().orElseThrow();
        assertThat(recovered.timeMillis() - downAt).isGreaterThanOrEqualTo(CONFIG.cooldownMillis());
        assertThat(d.state("psp-a", "bank-a")).isEqualTo(HealthState.HEALTHY);
    }

    @Test
    void recoveryNeedsSuccessesNotJustTime() {
        CusumDetector d = detector();
        SplittableRandom rng = new SplittableRandom(4);
        long t = feed(d, rng, T0, 5_000, 100, "psp-a", "bank-a", 0.003);
        t = feed(d, rng, t, 40, 100, "psp-a", "bank-a", 1.0);
        int before = transitions.size();

        // an hour later, still failing half the time: stays unhealthy
        feed(d, rng, t + 3_600_000, 500, 1_000, "psp-a", "bank-a", 0.5);

        assertThat(transitions.subList(before, transitions.size()))
                .noneMatch(x -> x.to() == HealthState.HEALTHY);
        assertThat(d.pspState("psp-a")).isEqualTo(HealthState.DOWN);
    }

    @Test
    void aDownKeyIsNotProbeableDuringItsCooldown() {
        CusumDetector d = detector();
        SplittableRandom rng = new SplittableRandom(5);
        long t = feed(d, rng, T0, 5_000, 100, "psp-a", "bank-a", 0.003);
        t = feed(d, rng, t, 40, 100, "psp-a", "bank-a", 1.0);
        long downAt = transitions.stream().filter(x -> x.bank() == null && x.to() == HealthState.DOWN)
                .findFirst().orElseThrow().timeMillis();

        assertThat(d.probeable("psp-a", "bank-a", downAt + CONFIG.cooldownMillis() - 1)).isFalse();
        assertThat(d.probeable("psp-a", "bank-b", downAt + CONFIG.cooldownMillis() - 1)).isFalse();
        assertThat(d.probeable("psp-a", "bank-a", downAt + CONFIG.cooldownMillis())).isTrue();
        assertThat(d.probeable("psp-b", "bank-a", downAt)).isTrue();
    }

    @Test
    void aBankPathAlarmsWithoutTheWholePsp() {
        CusumDetector d = detector();
        SplittableRandom rng = new SplittableRandom(6);
        long t = T0;
        for (int i = 0; i < 4_000; i++) { // mostly bank-a traffic, healthy
            t = feed(d, rng, t, 1, 100, "psp-a", i % 50 == 0 ? "bank-b" : "bank-a", 0.003);
        }
        // bank-b, a fiftieth of psp-a's traffic, fails every time: +2% at the PSP level
        for (int i = 0; i < 300; i++) {
            t = feed(d, rng, t, 1, 100, "psp-a", i % 50 == 0 ? "bank-b" : "bank-a", i % 50 == 0 ? 1.0 : 0.003);
        }

        assertThat(d.state("psp-a", "bank-b")).isNotEqualTo(HealthState.HEALTHY);
        assertThat(d.pspState("psp-a")).isEqualTo(HealthState.HEALTHY);
        assertThat(d.state("psp-a", "bank-a")).isEqualTo(HealthState.HEALTHY);
        assertThat(transitions).allMatch(x -> "bank-b".equals(x.bank()));
    }

    @Test
    void aTimeoutCountsOnceAtTheResponseAndItsResolutionIsIgnored() {
        List<HealthTransition> a = new ArrayList<>();
        List<HealthTransition> b = new ArrayList<>();
        CusumDetector timeouts = new CusumDetector(PSPS, BANKS, CONFIG, a::add);
        CusumDetector declines = new CusumDetector(PSPS, BANKS, CONFIG, b::add);
        long t = T0;
        for (int i = 0; i < 20; i++) {
            t += 100;
            timeouts.observe(response(t, i, "psp-a", "bank-a", Outcome.TIMEOUT));
            timeouts.observe(webhook(t, i, "psp-a", "bank-a", TECH)); // already counted: ignored
            declines.observe(response(t, i, "psp-a", "bank-a", TECH));
        }

        assertThat(a).isEqualTo(b);
        assertThat(a).isNotEmpty();
    }

    @Test
    void businessDeclinesPendingResponsesAndUnknownPspsAreIgnored() {
        CusumDetector d = detector();
        long t = T0;
        for (int i = 0; i < 200; i++) {
            t += 100;
            d.observe(response(t, i, "psp-a", "bank-a", BUSINESS));
            d.observe(response(t, 1_000 + i, "psp-a", "bank-a", Outcome.PENDING));
            d.observe(response(t, 2_000 + i, "psp-z", "bank-a", TECH));
            d.observe(webhook(t, 2_000 + i, "psp-a", "bank-a", BUSINESS));
        }

        assertThat(transitions).isEmpty();
        assertThat(d.state("psp-z", "bank-a")).isEqualTo(HealthState.HEALTHY);
        assertThat(d.probeable("psp-z", "bank-a", t)).isTrue();
    }

    @Test
    void aResolvedPendingAttemptCountsWhenItsOutcomeIsLearned() {
        CusumDetector d = detector();
        long t = T0;
        for (int i = 0; i < 20; i++) {
            t += 100;
            d.observe(response(t, i, "psp-a", "bank-a", Outcome.PENDING));
        }
        assertThat(transitions).isEmpty();
        for (int i = 0; i < 20; i++) {
            t += 100;
            d.observe(webhook(t, i, "psp-a", "bank-a", TECH));
        }

        assertThat(transitions).isNotEmpty();
    }

    @Test
    void unknownBanksUseThePspKeyOnly() {
        CusumDetector d = detector();
        long t = T0;
        for (int i = 0; i < 20; i++) {
            t += 100;
            d.observe(response(t, i, "psp-a", "bank-z", TECH));
        }

        assertThat(transitions).isNotEmpty().allMatch(x -> x.bank() == null);
        assertThat(d.state("psp-a", "bank-z")).isNotEqualTo(HealthState.HEALTHY);
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({
        "shift 0, 0, 4, 8",
        "shift above 0.5, 0.6, 4, 8",
        "alarm threshold 0, 0.05, 0, 8",
        "down below alarm, 0.05, 8, 4",
    })
    void configRejectsBadValues(String what, double shift, double h1, double h2) {
        assertThatThrownBy(() -> new CusumDetector.Config(shift, h1, h2, 3, 300_000, 3_600_000, 0.01, 50, 0.002))
                .as(what).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void configOfFixesEverythingButShiftAndAlarmThreshold() {
        CusumDetector.Config c = CusumDetector.Config.of(0.1, 6);

        assertThat(c.downThreshold()).isEqualTo(12);
        assertThat(c.recoveryThreshold()).isEqualTo(3);
        assertThat(c.cooldownMillis()).isEqualTo(300_000);
    }

    @Test
    void suspicionIsTheAlarmStatisticRelativeToTheThresholdCappedAtOne() {
        CusumDetector d = detector();
        assertThat(d.suspicion("psp-a", "bank-a")).isZero();
        assertThat(d.suspicion("unknown", "bank-a")).isZero();

        d.observe(response(T0, 1, "psp-a", "bank-a", TECH));
        double one = d.suspicion("psp-a", "bank-a");
        assertThat(one).isGreaterThan(0).isLessThan(1);
        assertThat(d.suspicion("psp-a", "bank-b")).as("the PSP key counts for every bank").isEqualTo(one);
        assertThat(d.suspicion("psp-b", "bank-a")).isZero();

        d.observe(response(T0 + 1, 2, "psp-a", "bank-a", TECH));
        assertThat(d.suspicion("psp-a", "bank-a")).isGreaterThan(one);

        for (int i = 3; i < 100; i++) {
            d.observe(response(T0 + i, i, "psp-a", "bank-a", TECH));
        }
        assertThat(d.suspicion("psp-a", "bank-a")).isEqualTo(1);
    }
}
