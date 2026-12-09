package io.railguard.sim.audit;

import static org.assertj.core.api.Assertions.assertThat;

import io.railguard.sim.run.SimulationResult;
import io.railguard.sim.run.SimulationRunner;
import io.railguard.sim.scenario.Scenario;
import io.railguard.sim.scenario.ScenarioLoader;
import io.railguard.sim.world.ObservationListener;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/** R6 with everything switched on: an incident scenario and a router that cascades and checks status. */
class CascadingDeterminismTest {

    static final Scenario SURGE = new ScenarioLoader()
            .load(Path.of("..", "scenarios", "holdout", "pending_surge.yaml")).withIntents(100_000);

    static SimulationResult run(long seed) {
        return SimulationRunner.run(SURGE, seed, (ids, rngs) -> new TestRouters.Compliant(ids), ObservationListener.NONE);
    }

    @Test
    void sameSeedGivesTheSameHashAndAudit() {
        SimulationResult first = run(42);
        run(7); // an unrelated run in between must not matter
        SimulationResult second = run(42);

        assertThat(first.attempts()).isGreaterThan(first.intents());
        assertThat(first.statusChecks()).isPositive();
        assertThat(second.resultsSha256()).isEqualTo(first.resultsSha256());
        assertThat(second.audit()).isEqualTo(first.audit());
        assertThat(second.groundTruth()).isEqualTo(first.groundTruth());
        assertThat(first.audit().withDeterminism(first.resultsSha256(), second.resultsSha256()).passed()).isTrue();
    }

    @Test
    void differentSeedGivesADifferentHash() {
        assertThat(run(42).resultsSha256()).isNotEqualTo(run(43).resultsSha256());
    }
}
