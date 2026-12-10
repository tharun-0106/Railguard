package io.railguard.experiments;

import static io.railguard.core.health.HealthState.DEGRADED;
import static io.railguard.core.health.HealthState.DOWN;
import static io.railguard.core.health.HealthState.HEALTHY;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import io.railguard.core.health.HealthState;
import io.railguard.core.health.HealthTransition;
import io.railguard.sim.scenario.Incident;
import io.railguard.sim.scenario.Scenario;
import io.railguard.sim.scenario.ScenarioLoader;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Detection metrics on hand-made transition logs against the holdout scenarios' incidents. */
class DetectionTest {

    static final long MIN = 60_000;

    static Scenario holdout(String name) {
        return new ScenarioLoader().load(Path.of("..", "scenarios", "holdout", name + ".yaml"));
    }

    static HealthTransition t(long time, String psp, String bank, HealthState from, HealthState to) {
        return new HealthTransition(time, psp, bank, from, to, 0);
    }

    @Test
    void delayRecoveryAndNoFalseAlarmForADetectedPspOutage() {
        Scenario s = holdout("psp_partial_outage"); // psp-a, every bank, 70 min
        Incident inc = s.incidents().getFirst();
        long start = inc.startMillis();
        long end = inc.endMillis();
        List<HealthTransition> log = List.of(
                t(start + 3 * MIN, "psp-a", null, HEALTHY, DEGRADED),
                t(start + 4 * MIN, "psp-a", "bank-c", HEALTHY, DOWN),
                t(start + 5 * MIN, "psp-a", null, DEGRADED, DOWN),
                t(end + 2 * MIN, "psp-a", null, DOWN, HEALTHY),
                t(end + 7 * MIN, "psp-a", "bank-c", DOWN, HEALTHY));

        Detection d = Detection.of(s, log, s.startMillis(), s.endMillis());

        assertThat(d.detectable()).isEqualTo(1);
        assertThat(d.detected()).isEqualTo(1);
        assertThat(d.delayMinutes()).isEqualTo(3.0);
        assertThat(d.recoveryMinutes()).isEqualTo(7.0);
        assertThat(d.falseAlarms()).isZero();
        assertThat(d.days()).isCloseTo(1.0, within(1e-12));
    }

    @Test
    void alarmsOnOtherPspsOrOutsideTheWindowAreFalseAndAMissCountsTheWholeIncident() {
        Scenario s = holdout("psp_partial_outage");
        Incident inc = s.incidents().getFirst();
        long start = inc.startMillis();
        long end = inc.endMillis();
        List<HealthTransition> log = List.of(
                t(start - 60 * MIN, "psp-a", null, HEALTHY, DEGRADED), // before: false, and recovered before
                t(start - 50 * MIN, "psp-a", null, DEGRADED, HEALTHY),
                t(start + 10 * MIN, "psp-b", "bank-a", HEALTHY, DEGRADED), // other PSP: false
                t(end + 29 * MIN, "psp-a", "bank-a", HEALTHY, DEGRADED), // after the end, within grace: no detection
                t(end + 31 * MIN, "psp-a", "bank-b", HEALTHY, DEGRADED)); // after grace: false

        Detection d = Detection.of(s, log, s.startMillis(), s.endMillis());

        assertThat(d.detected()).isZero();
        assertThat(d.delayMinutes()).isNaN();
        assertThat(d.delayOrMissMinutes()).isEqualTo(70.0);
        assertThat(d.falseAlarms()).isEqualTo(3);
    }

    @Test
    void anAlarmAlreadyActiveAtTheStartIsDetectionAtZeroAndRecoveryIsCensoredAtTheRunEnd() {
        Scenario s = holdout("psp_partial_outage");
        long start = s.incidents().getFirst().startMillis();
        long end = s.incidents().getFirst().endMillis();
        List<HealthTransition> log = List.of(t(start - MIN, "psp-a", "bank-d", HEALTHY, DOWN));

        Detection d = Detection.of(s, log, s.startMillis(), s.endMillis());

        assertThat(d.detected()).isEqualTo(1);
        assertThat(d.delayMinutes()).isZero();
        assertThat(d.recoverySumMs()).isEqualTo(s.endMillis() - end);
        assertThat(d.falseAlarms()).isEqualTo(1); // it started before the incident
    }

    @Test
    void aPspLevelAlarmDoesNotDetectAOneBankIncident() {
        Scenario s = holdout("bank_degradation"); // every PSP, bank-b only
        long start = s.incidents().getFirst().startMillis();
        List<HealthTransition> psp = List.of(t(start + MIN, "psp-c", null, HEALTHY, DEGRADED));
        List<HealthTransition> path = List.of(t(start + 2 * MIN, "psp-c", "bank-b", HEALTHY, DEGRADED));

        Detection byPsp = Detection.of(s, psp, s.startMillis(), s.endMillis());
        Detection byPath = Detection.of(s, path, s.startMillis(), s.endMillis());

        assertThat(byPsp.detected()).isZero();
        assertThat(byPsp.falseAlarms()).isEqualTo(1);
        assertThat(byPath.detected()).isEqualTo(1);
        assertThat(byPath.delayMinutes()).isEqualTo(2.0);
        assertThat(byPath.falseAlarms()).isZero();
    }

    @Test
    void onlyFailureEffectsMakeAnIncidentDetectable() {
        Scenario rush = holdout("peak_rush"); // an arrival surge plus a small psp-c decline increase
        Scenario quiet = holdout("quiet_day");

        assertThat(rush.incidents().stream().filter(Detection::detectable).toList()).hasSize(1);
        Detection d = Detection.of(quiet, List.of(t(quiet.startMillis() + MIN, "psp-a", null, HEALTHY, DEGRADED)),
                quiet.startMillis(), quiet.startMillis() + 12 * 3_600_000L);
        assertThat(d.detectable()).isZero();
        assertThat(d.detectedPercent()).isNaN();
        assertThat(d.falseAlarmsPerDay()).isEqualTo(2.0);
    }
}
