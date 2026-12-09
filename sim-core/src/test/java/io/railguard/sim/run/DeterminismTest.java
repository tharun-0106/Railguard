package io.railguard.sim.run;

import static org.assertj.core.api.Assertions.assertThat;

import io.railguard.sim.scenario.Scenario;
import io.railguard.sim.scenario.TestScenarios;
import io.railguard.sim.world.Observation;
import io.railguard.sim.world.UniformPspSelector;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Invariant R6: same seed + scenario + policy gives an identical results hash. */
class DeterminismTest {

    private final Scenario scenario = TestScenarios.baseline().withIntents(100_000);

    @Test
    void sameSeedGivesIdenticalResults() {
        SimulationResult first = SimulationRunner.run(scenario, 42);
        SimulationRunner.run(scenario, 7); // unrelated run in between must not matter
        SimulationResult second = SimulationRunner.run(scenario, 42);

        assertThat(second.resultsSha256()).isEqualTo(first.resultsSha256());
        assertThat(second).isEqualTo(first);
        assertThat(first.resultsSha256()).hasSize(64);
        assertThat(first.records()).isGreaterThan(first.intents());
    }

    @Test
    void sameSeedGivesIdenticalObservationStreams() {
        assertThat(observations(42)).isEqualTo(observations(42));
    }

    @Test
    void differentSeedGivesDifferentResults() {
        SimulationResult a = SimulationRunner.run(scenario, 42);
        SimulationResult b = SimulationRunner.run(scenario, 43);

        assertThat(b.resultsSha256()).isNotEqualTo(a.resultsSha256());
    }

    @Test
    void differentScenarioGivesDifferentResults() {
        SimulationResult a = SimulationRunner.run(scenario, 42);
        SimulationResult b = SimulationRunner.run(scenario.withIntents(100_001), 42);

        assertThat(b.resultsSha256()).isNotEqualTo(a.resultsSha256());
    }

    private List<Observation> observations(long seed) {
        List<Observation> seen = new ArrayList<>();
        SimulationRunner.run(scenario.withIntents(20_000), seed, UniformPspSelector.factory(), seen::add);
        return seen;
    }
}
