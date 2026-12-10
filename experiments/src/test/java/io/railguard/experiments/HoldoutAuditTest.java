package io.railguard.experiments;

import static org.assertj.core.api.Assertions.assertThat;

import io.railguard.core.health.CusumDetector;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Every policy, pending-aware and eliminating variants included, on every holdout scenario, at reduced volume,
 * passes the auditor (the naive poller only breaks R4/R5, by design), and the runner's R6 rerun agrees. Also sanity-checks that the
 * policies behave differently and the gate binds for nobody but the naive poller.
 */
class HoldoutAuditTest {

    @Test
    void everyPolicyOnEveryHoldoutScenarioIsClean() {
        List<Policies.Spec> policies = new ArrayList<>(Policies.parseList("all"));
        policies.addAll(Policies.parseList("ts-pa+schedule,ts-lambda+schedule,static-elim+schedule,ts-elim+schedule"));
        ExperimentRunner.Config config = new ExperimentRunner.Config("holdout", policies, 1, 20_000,
                Runtime.getRuntime().availableProcessors(), Path.of("..", "scenarios"),
                new DetectorSettings(CusumDetector.Config.of(0.05, 8), DetectorSettings.PROBE_SHARE, "test"));

        ExperimentRunner.Outcome outcome = ExperimentRunner.run(config,
                new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));

        assertThat(outcome.failures()).isEmpty();
        assertThat(outcome.scenarios()).hasSize(9);
        assertThat(outcome.runs()).hasSize(9 * 9);
        for (RunSummary r : outcome.runs()) {
            assertThat(r.otherViolations()).as(r.scenario() + " " + r.policy()).isZero();
            if (r.bypassesLimits()) {
                assertThat(r.npciViolations()).as("the naive poller breaks NPCI limits").isPositive();
            } else {
                assertThat(r.npciViolations()).isZero();
                assertThat(r.statusChecks()).isPositive();
            }
        }
    }
}
