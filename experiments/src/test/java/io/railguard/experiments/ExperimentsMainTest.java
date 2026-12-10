package io.railguard.experiments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ExperimentsMainTest {

    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final ByteArrayOutputStream err = new ByteArrayOutputStream();

    @TempDir
    static Path scenarios;

    /** A one-scenario holdout set: the repository's baseline plus its holdout pending surge. */
    @BeforeAll
    static void scenarioSet() throws IOException {
        Files.copy(Path.of("..", "scenarios", "baseline.yaml"), scenarios.resolve("baseline.yaml"));
        Files.createDirectories(scenarios.resolve("holdout"));
        Files.copy(Path.of("..", "scenarios", "holdout", "pending_surge.yaml"),
                scenarios.resolve("holdout").resolve("pending_surge.yaml"));
    }

    private int run(String... args) {
        return ExperimentsMain.run(args,
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
    }

    private int quickRun(Path outDir, int threads) {
        return run("--set", "holdout", "--policies", "all", "--seeds", "2", "--intents", "15000", "--threads",
                Integer.toString(threads), "--scenarios", scenarios.toString(), "--out", outDir.toString());
    }

    @Test
    void parsesDocumentedCommandLines() {
        ExperimentsMain.Options o = ExperimentsMain.parse(List.of("--set", "holdout", "--policies", "all", "--seeds",
                "50"));

        assertThat(o.set()).isEqualTo("holdout");
        assertThat(o.policies()).isEqualTo("all");
        assertThat(o.seeds()).isEqualTo(50);
        assertThat(o.intents()).isZero();
        assertThat(o.out()).isEqualTo(Path.of("docs"));
        assertThat(ExperimentsMain.command(o)).isEqualTo("scripts\\experiments.cmd --set holdout --policies all --seeds 50");
    }

    @Test
    void parsesScenarioFilterAndReportName() {
        ExperimentsMain.Options o = ExperimentsMain.parse(List.of("--set", "holdout", "--policies",
                "ts+schedule,ts-pa+schedule,ts-lambda+schedule", "--only", "pending_surge, upi_2025_03_replay",
                "--seeds", "50", "--report", "pending-aware"));

        assertThat(o.only()).containsExactly("pending_surge", "upi_2025_03_replay");
        assertThat(o.report()).isEqualTo("pending-aware");
        assertThat(ExperimentsMain.command(o)).isEqualTo("scripts\\experiments.cmd --set holdout --policies "
                + "ts+schedule,ts-pa+schedule,ts-lambda+schedule --seeds 50 --only pending_surge,upi_2025_03_replay "
                + "--report pending-aware");
        assertThat(Policies.parseList(o.policies())).extracting(Policies.Spec::routing)
                .containsExactly("ts", "ts-pa", "ts-lambda");
        assertThat(ExperimentsMain.parse(List.of()).report()).isEqualTo("baselines");
        assertThat(ExperimentsMain.parse(List.of()).only()).isEmpty();
    }

    @Test
    void unknownScenarioNameIsRejected() {
        assertThat(run("--only", "nope", "--scenarios", scenarios.toString())).isEqualTo(2);
        assertThat(err.toString(StandardCharsets.UTF_8)).contains("unknown scenario nope; known: [pending_surge]");
    }

    /** A named report gets its own section, CSVs and charts and leaves the baselines section alone. */
    @Test
    void namedReportWritesItsOwnSection(@TempDir Path outDir) throws IOException {
        assertThat(quickRun(outDir, 4)).isZero();
        String baselines = Files.readString(outDir.resolve("RESULTS.md"));

        assertThat(run("--set", "holdout", "--policies", "ts+schedule,ts-pa+schedule,ts-lambda+schedule", "--only",
                "pending_surge", "--report", "pending-aware", "--seeds", "2", "--intents", "15000", "--scenarios",
                scenarios.toString(), "--out", outDir.toString())).as(err.toString(StandardCharsets.UTF_8)).isZero();

        String both = Files.readString(outDir.resolve("RESULTS.md"));
        assertThat(both).startsWith(baselines);
        String section = both.substring(baselines.length());
        assertThat(section).contains("<!-- BEGIN GENERATED pending-aware-holdout -->",
                "## Pending-aware posterior on holdout scenarios", "`ts+schedule`", "`ts-pa+schedule`",
                "`ts-lambda+schedule`", "fixed before any run and not tuned", "--only pending_surge --report pending-aware",
                "charts/pending-aware-holdout-pending_surge.png");
        assertThat(outDir.resolve("charts").resolve("pending-aware-holdout-pending_surge.png")).isNotEmptyFile();
        assertThat(Files.readAllLines(outDir.resolve("results").resolve("pending-aware-holdout-runs.csv")))
                .hasSize(1 + 3 * 2);
    }

    @Test
    void helpPrintsUsage() {
        assertThat(run("--help")).isZero();
        assertThat(out.toString(StandardCharsets.UTF_8)).startsWith("usage:");
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource(delimiter = '|', value = {
        "--set validation          | --set must be train or holdout",
        "--seeds 0                 | --seeds must be between 1",
        "--seeds many              | --seeds must be an integer",
        "--seeds                   | --seeds needs a value",
        "--set train --tune        | nothing to tune yet",
        "--policies ts+poll        | unknown resolver poll",
        "--policies greedy+naive   | unknown routing policy greedy",
        "--fast                    | unknown argument --fast",
        "--report Pending_Aware    | --report must be lower-case words",
        "--only ,                  | --only needs at least one scenario name",
    })
    void rejectsBadArguments(String commandLine, String message) {
        assertThat(run(commandLine.split(" "))).isEqualTo(2);
        assertThat(err.toString(StandardCharsets.UTF_8)).contains(message);
    }

    @Test
    void unknownPolicyListIsRejectedBeforeRunning() {
        assertThatThrownBy(() -> Policies.parseList("ts")).hasMessageContaining("<routing>+<resolver>");
    }

    @Test
    void runWritesTablesCsvAndChartsKeepingHandWrittenText(@TempDir Path outDir) throws IOException {
        Files.writeString(outDir.resolve("RESULTS.md"), "# Results\n\nHand-written text.\n");

        assertThat(quickRun(outDir, 4)).as(err.toString(StandardCharsets.UTF_8)).isZero();
        String first = Files.readString(outDir.resolve("RESULTS.md"));
        assertThat(quickRun(outDir, 4)).isZero();
        String second = Files.readString(outDir.resolve("RESULTS.md"));

        assertThat(second).isEqualTo(first).startsWith("# Results\n\nHand-written text.\n\n<!-- BEGIN GENERATED");
        assertThat(second.split("BEGIN GENERATED baselines-holdout", -1)).hasSize(2);
        assertThat(second).contains("### pending_surge", "`ts+schedule`", "`ts+naive` †", "| n/a |",
                "seeds 1–2", "charts/baselines-holdout-pending_surge.png");
        assertThat(outDir.resolve("charts").resolve("baselines-holdout-pending_surge.png")).isNotEmptyFile();
        List<String> runs = Files.readAllLines(outDir.resolve("results").resolve("baselines-holdout-runs.csv"));
        assertThat(runs).hasSize(1 + 5 * 2);
        assertThat(Files.readString(outDir.resolve("results").resolve("baselines-holdout-summary.csv")))
                .contains("holdout,pending_surge,ts+schedule,success_rate,");
    }

    @Test
    void outputIsByteIdenticalForAnyThreadCount(@TempDir Path one, @TempDir Path four) throws IOException {
        assertThat(quickRun(one, 1)).isZero();
        assertThat(quickRun(four, 4)).isZero();

        for (String file : List.of("RESULTS.md", "results/baselines-holdout-runs.csv",
                "results/baselines-holdout-summary.csv")) {
            assertThat(Files.readString(four.resolve(file))).as(file).isEqualTo(Files.readString(one.resolve(file)));
        }
    }
}
