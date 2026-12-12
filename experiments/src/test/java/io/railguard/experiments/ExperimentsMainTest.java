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

    /** A frozen detector config for the runs (the repository's is written by the tuning run). */
    static Path detector;

    /**
     * Small sets: holdout is the repository's holdout pending surge; train is its train pending surge
     * and quiet day. All start from the repository's baseline.
     */
    @BeforeAll
    static void scenarioSet() throws IOException {
        Files.copy(Path.of("..", "scenarios", "baseline.yaml"), scenarios.resolve("baseline.yaml"));
        Files.createDirectories(scenarios.resolve("holdout"));
        Files.copy(Path.of("..", "scenarios", "holdout", "pending_surge.yaml"),
                scenarios.resolve("holdout").resolve("pending_surge.yaml"));
        Files.createDirectories(scenarios.resolve("train"));
        for (String name : List.of("pending_surge.yaml", "quiet_day.yaml")) {
            Files.copy(Path.of("..", "scenarios", "train", name), scenarios.resolve("train").resolve(name));
        }
        detector = scenarios.resolve("detector.yaml");
        new DetectorSettings(io.railguard.core.health.CusumDetector.Config.of(0.05, 8), DetectorSettings.PROBE_SHARE,
                "test").write(detector);
    }

    private int run(String... args) {
        return ExperimentsMain.run(args,
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
    }

    private int quickRun(Path outDir, int threads) {
        return run("--set", "holdout", "--policies", "all", "--seeds", "2", "--intents", "15000", "--threads",
                Integer.toString(threads), "--scenarios", scenarios.toString(), "--out", outDir.toString(),
                "--detector", detector.toString());
    }

    @Test
    void theReproduceCommandNamesTheLoggingPolicy() {
        ExperimentsMain.Options o = ExperimentsMain.parse(List.of("--policies", "ts+schedule,wrr+schedule",
                "--ope-log", "ts+schedule", "--report", "ope", "--seeds", "50", "--intents", "100000"));

        assertThat(o.opeLog()).isEqualTo("ts+schedule");
        assertThat(ExperimentsMain.command(o)).isEqualTo("scripts\\experiments.cmd --set holdout --policies "
                + "ts+schedule,wrr+schedule --seeds 50 --report ope --intents 100000 --ope-log ts+schedule");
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
        assertThat(run("--only", "nope", "--scenarios", scenarios.toString(), "--detector", detector.toString()))
                .isEqualTo(2);
        assertThat(err.toString(StandardCharsets.UTF_8)).contains("unknown scenario nope; known: [pending_surge]");
    }

    /** A named report gets its own section, CSVs and charts and leaves the baselines section alone. */
    @Test
    void namedReportWritesItsOwnSection(@TempDir Path outDir) throws IOException {
        assertThat(quickRun(outDir, 4)).isZero();
        String baselines = Files.readString(outDir.resolve("RESULTS.md"));

        assertThat(run("--set", "holdout", "--policies", "ts+schedule,ts-pa+schedule,ts-lambda+schedule", "--only",
                "pending_surge", "--report", "pending-aware", "--seeds", "2", "--intents", "15000", "--scenarios",
                scenarios.toString(), "--out", outDir.toString(), "--detector", detector.toString())).as(err.toString(StandardCharsets.UTF_8)).isZero();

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
        "--set holdout --tune      | --tune runs on --set train only",
        "--tune                    | --tune runs on --set train only",
        "--set train --tune --policies ts+schedule | drop --policies",
        "--set train --tune --report x | drop --policies",
        "--policies greedy-elim+schedule | unknown routing policy greedy-elim",
        "--detector                | --detector needs a value",
        "--policies ts+poll        | unknown resolver poll",
        "--policies greedy+naive   | unknown routing policy greedy",
        "--fast                    | unknown argument --fast",
        "--report Pending_Aware    | --report must be lower-case words",
        "--only ,                  | --only needs at least one scenario name",
        "--ope-log                 | --ope-log needs a value",
        "--policies ts+schedule,static+schedule --ope-log wrr+schedule | must be one of --policies",
        "--policies ts+schedule,swsr+schedule --ope-log ts+schedule | swsr+schedule has no fixed action distribution",
        "--policies ts+schedule,static-elim+schedule --ope-log ts+schedule | static-elim+schedule has no fixed",
        "--policies ts+schedule+cascade,wrr+schedule --ope-log ts+schedule+cascade | one attempt per intent",
        "--set train --tune --ope-log ts+schedule | drop --policies, --only, --report and --ope-log",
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
        assertThat(second).contains("### pending_surge", "`ts+schedule`", "`ts+naive` †",
                "| Policy (outage detection) | Detected % | Detection delay (min) | Recovery (min) | False alarms / day |",
                "δ = 0.05, h₁ = 8, h₂ = 16", "seeds 1–2", "charts/baselines-holdout-pending_surge.png");
        assertThat(second).doesNotContain("n/a", "Elimination (`-elim`)");
        assertThat(outDir.resolve("charts").resolve("baselines-holdout-pending_surge.png")).isNotEmptyFile();
        List<String> runs = Files.readAllLines(outDir.resolve("results").resolve("baselines-holdout-runs.csv"));
        assertThat(runs).hasSize(1 + 5 * 2);
        assertThat(Files.readString(outDir.resolve("results").resolve("baselines-holdout-summary.csv")))
                .contains("holdout,pending_surge,ts+schedule,success_rate,",
                        "holdout,pending_surge,ts+schedule,false_alarms_per_day,");
    }

    @Test
    void parsesTheElimSuffixOnAnyRoutingPolicy() {
        List<Policies.Spec> specs = Policies.parseList("ts-elim+schedule,static-elim+schedule,ts-pa-elim+naive,ts+schedule");

        assertThat(specs).extracting(Policies.Spec::eliminates).containsExactly(true, true, true, false);
        assertThat(specs).extracting(Policies.Spec::baseRouting).containsExactly("ts", "static", "ts-pa", "ts");
        assertThat(specs.get(2).bypassesLimits()).isTrue();
    }

    @Test
    void eliminatingPoliciesRunCleanAndAreDescribed(@TempDir Path outDir) throws IOException {
        assertThat(run("--set", "holdout", "--policies", "static+schedule,static-elim+schedule,ts-elim+schedule",
                "--report", "detection", "--seeds", "2", "--intents", "15000", "--scenarios", scenarios.toString(),
                "--out", outDir.toString(), "--detector", detector.toString()))
                .as(err.toString(StandardCharsets.UTF_8)).isZero();

        String section = Files.readString(outDir.resolve("RESULTS.md"));
        assertThat(section).contains("## Outage detection and elimination on holdout scenarios",
                "`static-elim+schedule`", "Elimination (`-elim`)", "ρ = 0.05");
    }

    @Test
    void feedbackCostReportHasTradeoffTablesAndCharts(@TempDir Path outDir) throws IOException {
        assertThat(run("--set", "holdout", "--policies",
                "ts-pa+schedule,ts-pa-k1+schedule,ts-pa+schedule+cascade,ts-pa-k1+schedule+cascade",
                "--report", "feedback-cost", "--seeds", "2", "--intents", "15000", "--scenarios", scenarios.toString(),
                "--out", outDir.toString(), "--detector", detector.toString()))
                .as(err.toString(StandardCharsets.UTF_8)).isZero();

        String section = Files.readString(outDir.resolve("RESULTS.md"));
        assertThat(section).contains("## Feedback-cost-aware routing and cascade on holdout scenarios",
                "### Trade-off: success vs status checks vs fees", "### Paired differences vs `ts-pa+schedule`",
                "### Trade-off on `pending_surge`", "| `ts-pa-k1+schedule+cascade` | 1 | yes |",
                "| `ts-pa+schedule` | — | no |", "Policies ending in `+cascade`",
                "charts/feedback-cost-holdout-tradeoff-checks.png", "Pending-aware variants");
        assertThat(section).doesNotContain("no cascade yet", "NaN");
        assertThat(outDir.resolve("charts").resolve("feedback-cost-holdout-tradeoff-checks.png")).isNotEmptyFile();
        assertThat(outDir.resolve("charts").resolve("feedback-cost-holdout-tradeoff-fees.png")).isNotEmptyFile();
        List<String> runs = Files.readAllLines(outDir.resolve("results").resolve("feedback-cost-holdout-runs.csv"));
        assertThat(runs.getFirst()).contains(",attempts,cascaded_intents,fees_paise,results_sha256");
        assertThat(runs).hasSize(1 + 4 * 2);
    }

    @Test
    void aMissingFrozenDetectorConfigAsksForTheTuningRun(@TempDir Path outDir) {
        assertThat(run("--set", "holdout", "--scenarios", scenarios.toString(), "--out", outDir.toString(),
                "--detector", outDir.resolve("none.yaml").toString())).isEqualTo(2);
        assertThat(err.toString(StandardCharsets.UTF_8)).contains("--set train --tune first");
    }

    /** Tuning reads train only, writes the frozen file it chose, and a RESULTS.md section with every row. */
    @Test
    void tuningWritesTheFrozenConfigAndItsTable(@TempDir Path outDir) throws IOException {
        Path frozen = outDir.resolve("config").resolve("detector.yaml");

        assertThat(run("--set", "train", "--tune", "--seeds", "2", "--intents", "10000", "--scenarios",
                scenarios.toString(), "--out", outDir.toString(), "--detector", frozen.toString()))
                .as(err.toString(StandardCharsets.UTF_8)).isZero();

        DetectorSettings settings = DetectorSettings.load(frozen);
        assertThat(Tuning.grid()).contains(settings.detector());
        assertThat(settings.probeShare()).isEqualTo(DetectorSettings.PROBE_SHARE);
        String results = Files.readString(outDir.resolve("RESULTS.md"));
        assertThat(results).contains("<!-- BEGIN GENERATED detector-tuning-train -->",
                "## Outage-detector tuning on train scenarios", "**chosen**", settings.describe(),
                "scripts\\experiments.cmd --set train --tune --seeds 2 --intents 10000", "2 scenarios");
        assertThat(results.split("\n\\| [0-9.]+ \\| [0-9]+ \\|", -1)).hasSize(1 + Tuning.grid().size());
    }

    private int opeRun(Path outDir, int threads) {
        return run("--set", "holdout", "--policies", "ts+schedule,static+schedule,wrr+schedule", "--ope-log",
                "ts+schedule", "--report", "ope", "--seeds", "2", "--intents", "15000", "--threads",
                Integer.toString(threads), "--scenarios", scenarios.toString(), "--out", outDir.toString(),
                "--detector", detector.toString());
    }

    @Test
    void offPolicyReportHasH4TablesChartsAndIsByteIdentical(@TempDir Path one, @TempDir Path four)
            throws IOException {
        assertThat(opeRun(one, 1)).as(err.toString(StandardCharsets.UTF_8)).isZero();
        assertThat(opeRun(four, 4)).as(err.toString(StandardCharsets.UTF_8)).isZero();

        String section = Files.readString(one.resolve("RESULTS.md"));
        assertThat(section).contains("## Off-policy evaluation with pending outcomes on holdout scenarios",
                "--ope-log ts+schedule", "### Off-policy evaluation with pending outcomes (H4)",
                "#### Rows pending at the cutoff", "#### H4: target `static+schedule`, all scenarios pooled",
                "#### H4: target `wrr+schedule`, all scenarios pooled",
                "#### H4: target `ts+schedule` (on-policy), all scenarios pooled",
                "| `dr-aware` |", "| `snips-drop` |", "| `ips-as-failure` |", "| `dr-aware` | as-failure |",
                "normal, 1 min", "incident, 1 h", "#### Incident windows on `pending_surge`",
                "charts/ope-holdout-ope-bias-wrr-schedule-incident.png");
        assertThat(section).doesNotContain("NaN");
        for (String target : List.of("static-schedule", "wrr-schedule", "ts-schedule")) {
            for (String kind : List.of("normal", "incident")) {
                assertThat(one.resolve("charts").resolve("ope-holdout-ope-bias-" + target + "-" + kind + ".png"))
                        .isNotEmptyFile();
            }
        }
        List<String> csv = Files.readAllLines(one.resolve("results").resolve("ope-holdout-ope.csv"));
        assertThat(csv.getFirst()).startsWith("target,on_policy,window,cutoff_ms,estimator,bias_pts");
        assertThat(csv).hasSize(1 + 3 * 2 * 3 * 12);
        for (String file : List.of("RESULTS.md", "results/ope-holdout-ope.csv", "results/ope-holdout-runs.csv")) {
            assertThat(Files.readString(four.resolve(file))).as(file).isEqualTo(Files.readString(one.resolve(file)));
        }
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
