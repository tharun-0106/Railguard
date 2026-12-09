package io.railguard.sim.scenario;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** The repository's train and holdout scenario files (DESIGN §6). */
class ScenarioFilesTest {

    static final Path ROOT = Path.of("..", "scenarios");
    static final List<String> NAMES = List.of("bank_degradation", "flapping", "peak_rush", "pending_surge",
            "psp_latency_spike", "psp_partial_outage", "slow_drift", "upi_2025_03_replay");

    static Map<String, Scenario> load(String set) throws IOException {
        Map<String, Scenario> byName = new TreeMap<>();
        try (Stream<Path> files = Files.list(ROOT.resolve(set))) {
            for (Path file : files.filter(f -> f.toString().endsWith(".yaml")).sorted().toList()) {
                Scenario s = new ScenarioLoader().load(file);
                assertThat(file.getFileName().toString()).isEqualTo(s.name() + ".yaml");
                byName.put(s.name(), s);
            }
        }
        return byName;
    }

    @Test
    void bothSetsHoldTheEightScenariosOfTheDesign() throws IOException {
        assertThat(load("train").keySet()).containsExactlyElementsOf(NAMES);
        assertThat(load("holdout").keySet()).containsExactlyElementsOf(NAMES);
    }

    @Test
    void everyScenarioIsTheBaselineWorldWithIncidents() throws IOException {
        Scenario baseline = TestScenarios.baseline();
        for (String set : List.of("train", "holdout")) {
            for (Scenario s : load(set).values()) {
                assertThat(s.incidents()).as(set + "/" + s.name()).isNotEmpty();
                assertThat(s.psps()).isEqualTo(baseline.psps());
                assertThat(s.banks()).isEqualTo(baseline.banks());
                assertThat(s.statusCheckLimits()).isEqualTo(baseline.statusCheckLimits());
                assertThat(s.intents()).isEqualTo(baseline.intents());
            }
        }
    }

    @Test
    void trainAndHoldoutDifferInEveryScenario() throws IOException {
        Map<String, Scenario> train = load("train");
        Map<String, Scenario> holdout = load("holdout");
        for (String name : NAMES) {
            List<Incident> a = train.get(name).incidents();
            List<Incident> b = holdout.get(name).incidents();
            assertThat(a.getFirst().at()).as(name + " timing").isNotEqualTo(b.getFirst().at());
            assertThat(a.getFirst().effects()).as(name + " magnitude").isNotEqualTo(b.getFirst().effects());
        }
    }
}
