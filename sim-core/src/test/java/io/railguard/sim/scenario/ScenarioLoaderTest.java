package io.railguard.sim.scenario;

import static io.railguard.sim.scenario.TestScenarios.baselineYaml;
import static io.railguard.sim.scenario.TestScenarios.replaceOnce;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.railguard.core.payment.PaymentMethod;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ScenarioLoaderTest {

    private final ScenarioLoader loader = new ScenarioLoader();

    @Test
    void loadsTheBaselineScenario() {
        Scenario s = TestScenarios.baseline();

        assertThat(s.name()).isEqualTo("baseline");
        assertThat(s.startTime()).isEqualTo(OffsetDateTime.parse("2025-09-01T00:00:00+05:30"));
        assertThat(s.durationHours()).isEqualTo(24);
        assertThat(s.intents()).isEqualTo(1_000_000);
        assertThat(s.endMillis() - s.startMillis()).isEqualTo(24 * 3_600_000L);
        assertThat(s.psps()).hasSize(4);
        assertThat(s.banks()).hasSize(8);
        assertThat(s.methods()).extracting(Scenario.MethodSpec::method).containsExactly(
                PaymentMethod.UPI_INTENT, PaymentMethod.UPI_COLLECT, PaymentMethod.CARD, PaymentMethod.NETBANKING);
        assertThat(s.peakWindows()).extracting(Scenario.PeakWindow::fromMinute, Scenario.PeakWindow::toMinute)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(600, 780),
                        org.assertj.core.groups.Tuple.tuple(1020, 1290));
        assertThat(s.psps().getFirst().techDeclineRate()).containsKeys(PaymentMethod.values());
        assertThat(s.banks().getFirst().pendingDelayMs()).hasSize(3);
    }

    @Test
    void withIntentsChangesOnlyTheCount() {
        Scenario s = TestScenarios.baseline();
        Scenario smaller = s.withIntents(1_000);

        assertThat(smaller.intents()).isEqualTo(1_000);
        assertThat(smaller.withIntents(s.intents())).isEqualTo(s);
    }

    @ParameterizedTest(name = "{2}")
    @CsvSource(delimiter = '|', ignoreLeadingAndTrailingWhitespace = false, value = {
        "name: baseline|name: baseline\\nnmae: typo|nmae",
        "durationHours: 24\\n|\\n|durationHours",
        "intents: 1000000|intents: 0|intents must be positive",
        "deliveryProbability: 0.90|deliveryProbability: 1.5|deliveryProbability must be a probability",
        "share: 0.55|share: 0.65|methods must sum to 1",
        "id: bank-h,|id: bank-g,|banks ids must be unique",
        "techDeclineRate: { UPI_COLLECT: 0.0025, UPI_INTENT: 0.0020, CARD: 0.0030, NETBANKING: 0.0035 }"
                + "|techDeclineRate: { UPI_COLLECT: 0.0025, UPI_INTENT: 0.0020, CARD: 0.0030 }"
                + "|no techDeclineRate for method NETBANKING",
        "{ from: \"10:00\", to: \"13:00\" }|{ from: \"13:00\", to: \"10:00\" }|must end after it starts",
        "start: \"2025-09-01T00:00:00+05:30\"|start: \"2025-09-01T00:00:00\"|ISO-8601 with offset",
        "start: \"2025-09-01T00:00:00+05:30\"|start: \"2025-09-01T00:00:30+05:30\"|whole minute",
        "{ name: small,  minPaise: 0,|{ name: small,  minPaise: 10,|first amount band must start at 0",
        "method: CARD, |method: UPI_INTENT, |method listed twice",
        "statusApiCapacityPerSecond: 100|statusApiCapacityPerSecond: 0|statusApiCapacityPerSecond must be positive",
        "{ weight: 0.80, median: 90000, sigma: 0.9 }, { weight: 0.15, median: 900000, sigma: 0.8 }, { weight: 0.05, median: 5400000, sigma: 0.6 } ] }\\n  - { id: bank-b"
                + "|{ weight: 0.70, median: 90000, sigma: 0.9 }, { weight: 0.15, median: 900000, sigma: 0.8 }, { weight: 0.05, median: 5400000, sigma: 0.6 } ] }\\n  - { id: bank-b"
                + "|pendingDelayMs weights must sum to 1",
    })
    void rejectsInvalidScenarios(String target, String replacement, String expectedMessage) {
        String yaml = replaceOnce(baselineYaml(), target.replace("\\n", "\n"), replacement.replace("\\n", "\n"));

        assertThatThrownBy(() -> loader.parse(yaml, "edited.yaml"))
                .isInstanceOf(ScenarioException.class)
                .hasMessageContaining("edited.yaml")
                .hasMessageContaining(expectedMessage);
    }

    @Test
    void missingFileIsReported() {
        assertThatThrownBy(() -> loader.load(Path.of("no-such-scenario.yaml")))
                .isInstanceOf(ScenarioException.class)
                .hasMessageContaining("no-such-scenario.yaml");
    }

    @Test
    void fileWithBaseReplacesWholeTopLevelKeys(@TempDir Path dir) throws IOException {
        Files.writeString(dir.resolve("world.yaml"), baselineYaml());
        Files.createDirectories(dir.resolve("set"));
        Path child = dir.resolve("set").resolve("child.yaml");
        Files.writeString(child, """
                base: ../world.yaml
                name: child
                description: A child scenario.
                peakWindows:
                  - { from: "18:00", to: "19:00" }
                """);

        Scenario s = loader.load(child);
        Scenario base = TestScenarios.baseline();

        assertThat(s.name()).isEqualTo("child");
        assertThat(s.peakWindows()).hasSize(1);
        assertThat(s.psps()).isEqualTo(base.psps());
        assertThat(s.banks()).isEqualTo(base.banks());
        assertThat(s.statusCheckLimits()).isEqualTo(base.statusCheckLimits());
    }

    @Test
    void childStillFailsOnUnknownKeys(@TempDir Path dir) throws IOException {
        Files.writeString(dir.resolve("world.yaml"), baselineYaml());
        Path child = dir.resolve("child.yaml");
        Files.writeString(child, "base: world.yaml\nnmae: typo\n");

        assertThatThrownBy(() -> loader.load(child))
                .isInstanceOf(ScenarioException.class)
                .hasMessageContaining("nmae");
    }

    @Test
    void baseWithABaseIsRejected(@TempDir Path dir) throws IOException {
        Files.writeString(dir.resolve("world.yaml"), baselineYaml());
        Files.writeString(dir.resolve("middle.yaml"), "base: world.yaml\nname: middle\n");
        Path child = dir.resolve("child.yaml");
        Files.writeString(child, "base: middle.yaml\nname: child\n");

        assertThatThrownBy(() -> loader.load(child))
                .isInstanceOf(ScenarioException.class)
                .hasMessageContaining("only one level");
    }

    @Test
    void missingBaseIsReported(@TempDir Path dir) throws IOException {
        Path child = dir.resolve("child.yaml");
        Files.writeString(child, "base: nowhere.yaml\nname: child\n");

        assertThatThrownBy(() -> loader.load(child))
                .isInstanceOf(ScenarioException.class)
                .hasMessageContaining("nowhere.yaml");
    }
}
