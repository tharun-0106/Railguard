package io.railguard.experiments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.railguard.core.health.CusumDetector;
import io.railguard.sim.run.SimulationResult;
import io.railguard.sim.run.SimulationRunner;
import io.railguard.sim.scenario.Scenario;
import io.railguard.sim.world.ObservationListener;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** The frozen detector file, the tuning rule, and what attaching detectors does to a run. */
class DetectorSettingsTest {

    static final DetectorSettings SETTINGS = new DetectorSettings(CusumDetector.Config.of(0.1, 12), 0.05,
            "scenarios/train, ts+schedule, seeds 1-20, 200000 intents");

    @Test
    void roundTripsThroughTheFile(@TempDir Path dir) {
        Path file = dir.resolve("config").resolve("detector.yaml");
        SETTINGS.write(file);

        assertThat(DetectorSettings.load(file)).isEqualTo(SETTINGS);
        assertThat(SETTINGS.describe()).isEqualTo("δ = 0.1, h₁ = 12, h₂ = 24, h_r = 3, cool-down 5 min, ρ = 0.05");
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', value = {
        "unknown key        | color: red           | unknown key color",
        "repeated key       | shift: 0.1           | key shift repeated",
        "not a number       | NUMBER               | shift must be a number",
        "no colon           | just text            | expected 'key: value'",
    })
    void rejectsMalformedFiles(String what, String line, String message) {
        String text = SETTINGS.render();
        String broken = line.equals("NUMBER") ? text.replace("shift: 0.1", "shift: lots") : text + line + "\n";

        assertThatThrownBy(() -> DetectorSettings.parse(broken, "f")).as(what).hasMessageContaining(message);
    }

    @Test
    void rejectsAMissingKey() {
        String text = SETTINGS.render().replace("minRate: 0.002\n", "");

        assertThatThrownBy(() -> DetectorSettings.parse(text, "f")).hasMessageContaining("missing key minRate");
    }

    static Tuning.Row row(double shift, double h, double falseAlarms, double delay) {
        return new Tuning.Row(CusumDetector.Config.of(shift, h), ci(falseAlarms), ci(delay), ci(100), ci(delay),
                ci(5));
    }

    static Bootstrap.Ci ci(double v) {
        return new Bootstrap.Ci(v, v, v, 1);
    }

    @Test
    void tuningPicksTheFastestFeasibleConfigurationThenFewerFalseAlarmsThenGridOrder() {
        List<Tuning.Row> rows = List.of(
                row(0.02, 2, 5.0, 1.0), // fastest, but over the false-alarm cap
                row(0.02, 3, 0.9, 4.0),
                row(0.05, 4, 0.5, 4.0), // same delay, fewer false alarms: chosen
                row(0.05, 6, 0.5, 4.0), // identical: grid order keeps the earlier one
                row(0.10, 8, 0.0, 9.0));

        assertThat(Tuning.choose(rows)).isEqualTo(2);
        assertThat(Tuning.choose(List.of(row(0.02, 2, 3.0, 1.0), row(0.02, 3, 2.0, 2.0)))).as("none feasible")
                .isEqualTo(1);
        assertThat(Tuning.grid()).hasSize(Tuning.SHIFTS.length * Tuning.ALARM_THRESHOLDS.length);
    }

    /** Shadow detectors only watch: a run's results are identical with none, one or many attached. */
    @Test
    void shadowDetectorsDoNotChangeARunButEliminationDoes() {
        Scenario s = DetectionTest.holdout("psp_partial_outage").withIntents(20_000);
        Policies.RouterSetup setup = Policies.RouterSetup.of(s);
        Policies.Spec ts = Policies.parse("ts+schedule");

        SimulationResult none = SimulationRunner.run(s, 3, Policies.factory(ts, setup, List.of(), 0.05, r -> {}),
                ObservationListener.NONE);
        SimulationResult many = SimulationRunner.run(s, 3, Policies.factory(ts, setup, Tuning.grid(), 0.05, r -> {}),
                ObservationListener.NONE);
        List<Policies.Instruments> built = new ArrayList<>();
        SimulationResult elim = SimulationRunner.run(s, 3, Policies.factory(Policies.parse("ts-elim+schedule"), setup,
                List.of(CusumDetector.Config.of(0.05, 4)), 0.05, built::add), ObservationListener.NONE);

        assertThat(many.resultsSha256()).isEqualTo(none.resultsSha256());
        assertThat(built.getFirst().health().getFirst()).as("the outage is detected").isNotEmpty();
        assertThat(elim.resultsSha256()).isNotEqualTo(none.resultsSha256());
        assertThat(elim.audit().passed()).isTrue();
    }

    @Test
    void anEliminatingSpecNeedsADetector() {
        Scenario s = DetectionTest.holdout("quiet_day");

        assertThatThrownBy(() -> Policies.factory(Policies.parse("ts-elim+schedule"), Policies.RouterSetup.of(s),
                List.of(), 0.05, r -> {})).hasMessageContaining("needs a detector");
    }
}
