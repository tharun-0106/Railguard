package io.railguard.core.posterior;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import io.railguard.core.outcome.DeclineCodes;
import io.railguard.core.outcome.Outcome;
import io.railguard.core.posterior.ResolutionSurvival.Kind;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ResolutionSurvivalTest {

    static final List<String> PSPS = List.of("psp-a", "psp-b");
    static final List<String> BANKS = List.of("bank-a", "bank-b");
    static final Outcome TECH = new Outcome.TechnicalDecline(DeclineCodes.UPI_DEBIT_FAILED);
    static final Outcome BUSINESS = new Outcome.BusinessDecline(DeclineCodes.UPI_INSUFFICIENT_FUNDS);
    /** Bins [0, 1 s), [1 s, 2 s), [2 s, 3 s), [3 s, ∞); no decay; pooling negligible. */
    static final ResolutionSurvival.Config EXACT = new ResolutionSurvival.Config(1e15, 1e-9, 0.5, 0.5,
            new long[] {0, 1_000, 2_000, 3_000});
    static final long T0 = 1_756_684_800_000L;

    static ResolutionSurvival exact() {
        return new ResolutionSurvival(PSPS, BANKS, EXACT);
    }

    /** Starts {@code n} pending attempts on (psp-a, bank-a) at {@code t}, ids from {@code firstId}. */
    static void startMany(ResolutionSurvival s, long firstId, int n, long t) {
        for (int i = 0; i < n; i++) {
            s.start(firstId + i, "psp-a", "bank-a", Kind.PENDING, t);
        }
    }

    @Test
    void everyAttemptResolvedGivesTheEmpiricalStepCurve() {
        ResolutionSurvival s = exact();
        startMany(s, 0, 10, T0);
        long id = 0;
        for (int i = 0; i < 4; i++) {
            s.resolve(id++, Outcome.SUCCESS, T0 + 500);
        }
        for (int i = 0; i < 3; i++) {
            s.resolve(id++, Outcome.SUCCESS, T0 + 1_500);
        }
        for (int i = 0; i < 2; i++) {
            s.resolve(id++, Outcome.SUCCESS, T0 + 2_500);
        }
        s.resolve(id, Outcome.SUCCESS, T0 + 3_500);
        s.update(T0 + 4_000);

        // hazards 4/10, 3/6, 2/3, 1/1: S at the bin edges is 1, 0.6, 0.3, 0.1
        assertThat(s.survival("psp-a", "bank-a", Kind.PENDING, 0)).isCloseTo(1.0, within(1e-9));
        assertThat(s.survival("psp-a", "bank-a", Kind.PENDING, 1_000)).isCloseTo(0.6, within(1e-9));
        assertThat(s.survival("psp-a", "bank-a", Kind.PENDING, 2_000)).isCloseTo(0.3, within(1e-9));
        assertThat(s.survival("psp-a", "bank-a", Kind.PENDING, 3_000)).isCloseTo(0.1, within(1e-9));
        assertThat(s.survival("psp-a", "bank-a", Kind.PENDING, 3_000_000)).isCloseTo(0.1, within(1e-9));
        // geometric within a bin
        assertThat(s.survival("psp-a", "bank-a", Kind.PENDING, 500)).isCloseTo(Math.sqrt(0.6), within(1e-9));
        assertThat(s.openCount()).isZero();
    }

    /** Censored (still open) attempts are at risk in the bins they passed and half at risk in their own. */
    @Test
    void openAttemptsAreRightCensored() {
        ResolutionSurvival s = exact();
        startMany(s, 0, 10, T0);
        s.resolve(0, Outcome.SUCCESS, T0 + 500);
        s.resolve(1, Outcome.SUCCESS, T0 + 500);
        s.resolve(2, TECH, T0 + 1_200);
        s.resolve(3, TECH, T0 + 1_200);
        s.resolve(4, TECH, T0 + 1_200);
        s.update(T0 + 1_500); // five still open, all in bin 1

        double h0 = 2.0 / 10;
        double h1 = 3.0 / (8 - 0.5 * 5);
        assertThat(s.survival("psp-a", "bank-a", Kind.PENDING, 1_000)).isCloseTo(1 - h0, within(1e-9));
        assertThat(s.survival("psp-a", "bank-a", Kind.PENDING, 2_000)).isCloseTo((1 - h0) * (1 - h1), within(1e-9));
        assertThat(s.openCount()).isEqualTo(5);
    }

    @Test
    void eventualSuccessDependsOnAge() {
        ResolutionSurvival s = exact();
        startMany(s, 0, 10, T0);
        for (long id = 0; id < 4; id++) {
            s.resolve(id, Outcome.SUCCESS, T0 + 500); // quick ones succeed
        }
        for (long id = 4; id < 10; id++) {
            s.resolve(id, TECH, T0 + 2_500); // slow ones fail
        }
        s.update(T0 + 5_000);

        assertThat(s.eventualSuccess("psp-a", "bank-a", Kind.PENDING, 0)).isCloseTo(0.4, within(1e-6));
        assertThat(s.eventualFailure("psp-a", "bank-a", Kind.PENDING, 0)).isCloseTo(0.6, within(1e-6));
        assertThat(s.eventualSuccess("psp-a", "bank-a", Kind.PENDING, 1_500)).isCloseTo(0.0, within(1e-6));
        assertThat(s.eventualFailure("psp-a", "bank-a", Kind.PENDING, 1_500)).isCloseTo(1.0, within(1e-6));
    }

    @Test
    void businessDeclinesResolveButAreNeitherSuccessNorFailure() {
        ResolutionSurvival s = exact();
        startMany(s, 0, 4, T0);
        s.resolve(0, Outcome.SUCCESS, T0 + 500);
        s.resolve(1, BUSINESS, T0 + 500);
        s.resolve(2, BUSINESS, T0 + 500);
        s.resolve(3, TECH, T0 + 500);
        s.update(T0 + 600);

        assertThat(s.survival("psp-a", "bank-a", Kind.PENDING, 1_000)).isCloseTo(0.0, within(1e-6));
        assertThat(s.eventualSuccess("psp-a", "bank-a", Kind.PENDING, 0)).isCloseTo(0.25, within(1e-6));
        assertThat(s.eventualFailure("psp-a", "bank-a", Kind.PENDING, 0)).isCloseTo(0.25, within(1e-6));
    }

    @Test
    void withoutDataTheGlobalPriorHolds() {
        ResolutionSurvival s = new ResolutionSurvival(PSPS, BANKS, ResolutionSurvival.Config.defaults());
        s.update(T0);

        assertThat(s.eventualSuccess("psp-a", "bank-a", Kind.PENDING, 60_000)).isCloseTo(0.5, within(1e-12));
        assertThat(s.survival("psp-a", "bank-a", Kind.PENDING, 15_000)).isCloseTo(0.5, within(1e-12));
    }

    /** An empty (PSP, bank) cell, an unknown bank and an unknown PSP fall back to their parents. */
    @Test
    void sparseCellsFallBackToTheirParents() {
        ResolutionSurvival s = new ResolutionSurvival(PSPS, BANKS, ResolutionSurvival.Config.defaults());
        for (long id = 0; id < 2_000; id++) {
            s.start(id, "psp-a", "bank-a", Kind.PENDING, T0);
        }
        for (long id = 0; id < 2_000; id++) {
            s.resolve(id, id % 10 < 9 ? Outcome.SUCCESS : TECH, T0 + 5_000);
        }
        s.update(T0 + 10_000);

        double own = s.eventualSuccess("psp-a", "bank-a", Kind.PENDING, 0);
        assertThat(own).isCloseTo(0.9, within(0.01));
        assertThat(s.eventualSuccess("psp-a", "bank-b", Kind.PENDING, 0)).isEqualTo(
                s.eventualSuccess("psp-a", "bank-z", Kind.PENDING, 0));
        assertThat(s.eventualSuccess("psp-a", "bank-b", Kind.PENDING, 0)).isCloseTo(0.9, within(0.01));
        assertThat(s.eventualSuccess("psp-b", "bank-a", Kind.PENDING, 0)).isCloseTo(0.9, within(0.02));
        assertThat(s.eventualSuccess("psp-z", "bank-a", Kind.PENDING, 0)).isCloseTo(0.9, within(0.02));
        // the other kind has no data at all
        assertThat(s.eventualSuccess("psp-a", "bank-a", Kind.TIMEOUT, 0)).isCloseTo(0.5, within(1e-9));
    }

    @Test
    void pendingAndTimeoutAreEstimatedApart() {
        ResolutionSurvival s = exact();
        for (long id = 0; id < 10; id++) {
            s.start(id, "psp-a", "bank-a", id < 5 ? Kind.PENDING : Kind.TIMEOUT, T0);
        }
        for (long id = 0; id < 10; id++) {
            s.resolve(id, id < 5 ? Outcome.SUCCESS : TECH, T0 + 500);
        }
        s.update(T0 + 1_000);

        assertThat(s.eventualSuccess("psp-a", "bank-a", Kind.PENDING, 0)).isCloseTo(1.0, within(1e-6));
        assertThat(s.eventualSuccess("psp-a", "bank-a", Kind.TIMEOUT, 0)).isCloseTo(0.0, within(1e-6));
    }

    /** Old evidence fades with the half-life, so a change of regime takes over. */
    @Test
    void decayLetsANewRegimeTakeOver() {
        ResolutionSurvival.Config config = ResolutionSurvival.Config.defaults();
        ResolutionSurvival s = new ResolutionSurvival(PSPS, BANKS, config);
        for (long id = 0; id < 1_000; id++) {
            s.start(id, "psp-a", "bank-a", Kind.PENDING, T0);
        }
        for (long id = 0; id < 1_000; id++) {
            s.resolve(id, Outcome.SUCCESS, T0 + 1_000);
        }
        s.update(T0 + 2_000);
        assertThat(s.eventualSuccess("psp-a", "bank-a", Kind.PENDING, 0)).isGreaterThan(0.95);

        long later = T0 + 10 * (long) config.halfLifeMillis();
        for (long id = 1_000; id < 2_000; id++) {
            s.start(id, "psp-a", "bank-a", Kind.PENDING, later);
        }
        for (long id = 1_000; id < 2_000; id++) {
            s.resolve(id, TECH, later + 1_000);
        }
        s.update(later + 2_000);
        assertThat(s.eventualSuccess("psp-a", "bank-a", Kind.PENDING, 0)).isLessThan(0.05);
    }

    @Test
    void resolvingAnUnknownOrResolvedAttemptIsIgnored() {
        ResolutionSurvival s = exact();
        s.start(1, "psp-a", "bank-a", Kind.PENDING, T0);

        assertThat(s.resolve(2, Outcome.SUCCESS, T0 + 1)).isFalse();
        assertThat(s.resolve(1, Outcome.SUCCESS, T0 + 2)).isTrue();
        assertThat(s.resolve(1, TECH, T0 + 3)).isFalse();
        assertThat(s.start(3, "psp-z", "bank-a", Kind.PENDING, T0 + 4)).isFalse();
    }

    @Test
    void rejectsMisuse() {
        ResolutionSurvival s = exact();
        s.start(1, "psp-a", "bank-a", Kind.PENDING, T0);

        assertThatThrownBy(() -> s.start(1, "psp-a", "bank-a", Kind.PENDING, T0)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> s.resolve(1, Outcome.PENDING, T0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> s.update(T0 - 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Kind.of(Outcome.SUCCESS)).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @CsvSource({
        "1000, 20, 0.5, 0.5, '1,2'", // edges must start at 0
        "1000, 20, 0.5, 0.5, '0,2,2'", // strictly increasing
        "1000, 0, 0.5, 0.5, '0,2'", // prior strength
        "1000, 20, 0, 0.5, '0,2'", // prior hazard
        "1000, 20, 0.5, 1.5, '0,2'", // prior success
        "-1, 20, 0.5, 0.5, '0,2'", // half-life
    })
    void configRejectsBadValues(double halfLife, double strength, double hazard, double success, String edges) {
        long[] e = Arrays.stream(edges.split(",")).mapToLong(Long::parseLong).toArray();
        assertThatThrownBy(() -> new ResolutionSurvival.Config(halfLife, strength, hazard, success, e))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
