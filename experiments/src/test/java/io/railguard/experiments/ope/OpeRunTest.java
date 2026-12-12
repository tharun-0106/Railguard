package io.railguard.experiments.ope;

import static org.assertj.core.api.Assertions.assertThat;

import io.railguard.experiments.Policies;
import io.railguard.ope.estimate.Estimators;
import io.railguard.ope.estimate.OffPolicyEstimator;
import io.railguard.ope.estimate.TargetPolicy;
import io.railguard.sim.run.SimulationResult;
import io.railguard.sim.run.SimulationRunner;
import io.railguard.sim.scenario.Scenario;
import io.railguard.sim.world.ObservationListener;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * End to end on a quiet day: logged by {@code wrr}, whose logged propensities are exact, every
 * estimator of the {@code static} target lands close to {@code static}'s own online run once the log
 * has had an hour to resolve, and the evaluation is deterministic.
 */
class OpeRunTest {

    @Test
    void exactPropensitiesGiveCloseEstimatesOfAnotherPolicy() {
        Scenario s = DecisionLogTest.holdout("quiet_day", 40_000);
        Policies.RouterSetup setup = Policies.RouterSetup.of(s);
        DecisionLog log = new DecisionLog();
        SimulationRunner.run(s, 4, DecisionLog.recording(Policies.factory(Policies.parse("wrr+schedule"), setup,
                DecisionLogTest.DETECTORS, 0.05, r -> {}), log), ObservationListener.NONE);
        Policies.Spec target = Policies.parse("static+schedule");
        SimulationResult online = SimulationRunner.run(s, 4, Policies.factory(target, setup,
                DecisionLogTest.DETECTORS, 0.05, r -> {}), ObservationListener.NONE);
        List<Windows.Window> windows = Windows.of(s, OpeRun.maxCutoffMillis());
        List<TargetPolicy> targets = List.of(TargetPolicy.of("static", Policies.actionProbabilities(target, setup)));

        OpeRun.LogResult result = OpeRun.evaluate(setup.psps(), setup.banks(), log.records(), windows, targets,
                s.startMillis());
        OpeRun.LogResult again = OpeRun.evaluate(setup.psps(), setup.banks(), log.records(), windows, targets,
                s.startMillis());

        List<OffPolicyEstimator> grid = Estimators.grid();
        int hour = OpeRun.CUTOFFS_MILLIS.indexOf(3_600_000L);
        for (int e = 0; e < grid.size(); e++) {
            double error = 0;
            for (int w = 0; w < windows.size(); w++) {
                error += result.values()[w][hour][0][e] - windows.get(w).value(s, online.metrics());
            }
            error /= windows.size();
            assertThat(error).as(grid.get(e).name()).isBetween(-0.02, 0.02);
        }
        assertThat(windows).hasSize(23);
        assertThat(again.values()).isDeepEqualTo(result.values());
        assertThat(again.pendingShare()).isDeepEqualTo(result.pendingShare());
    }
}
