package io.railguard.sim.run;

import static org.assertj.core.api.Assertions.assertThat;

import io.railguard.sim.scenario.Scenario;
import io.railguard.sim.scenario.TestScenarios;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The baseline world meets the DESIGN §6 calibration targets. */
class CalibrationTest {

    @ParameterizedTest(name = "seed {0}")
    @ValueSource(longs = {1, 2, 3})
    void baselineMeetsCalibrationTargets(long seed) {
        SimulationResult result = SimulationRunner.run(TestScenarios.baseline().withIntents(200_000), seed);
        CalibrationReport report = result.calibration();

        assertThat(report.checks()).as(report.render()).allMatch(CalibrationReport.Check::passed);
        assertThat(report.passed()).isTrue();
        assertThat(report.render()).contains("calibration: PASS");
        assertThat(report.banks()).hasSize(8);
        assertThat(report.psps()).hasSize(4);
        assertThat(report.overall().attempts()).isEqualTo(result.intents());
    }

    @Test
    void miscalibratedWorldFails() {
        // Raise bank-a's pending rate tenfold: overall pending leaves its band.
        Scenario bad = TestScenarios.baselineWith(
                "id: bank-a, share: 0.22, techDeclineRate: 0.0035, pendingRate: 0.020,",
                "id: bank-a, share: 0.22, techDeclineRate: 0.0035, pendingRate: 0.200,");

        CalibrationReport report = SimulationRunner.run(bad.withIntents(50_000), 1).calibration();

        assertThat(report.passed()).isFalse();
        assertThat(report.checks()).filteredOn(c -> !c.passed()).extracting(CalibrationReport.Check::name)
                .containsExactly("pending, overall");
        assertThat(report.render()).contains("calibration: FAIL");
    }
}
