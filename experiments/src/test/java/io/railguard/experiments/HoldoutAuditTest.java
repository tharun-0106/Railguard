package io.railguard.experiments;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * Every policy on every holdout scenario, at reduced volume, passes the auditor (the naive poller
 * only breaks R4/R5, by design), and the runner's R6 rerun agrees. Also sanity-checks that the
 * policies behave differently and the gate binds for nobody but the naive poller.
 */
class HoldoutAuditTest {

    @Test
    void everyPolicyOnEveryHoldoutScenarioIsClean() {
        ExperimentRunner.Config config = new ExperimentRunner.Config("holdout", Policies.parseList("all"), 1, 20_000,
                Runtime.getRuntime().availableProcessors(), Path.of("..", "scenarios"));

        ExperimentRunner.Outcome outcome = ExperimentRunner.run(config,
                new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));

        assertThat(outcome.failures()).isEmpty();
        assertThat(outcome.scenarios()).hasSize(8);
        assertThat(outcome.runs()).hasSize(8 * 5);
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
