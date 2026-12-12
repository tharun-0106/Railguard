package io.railguard.experiments;

import java.io.PrintStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/**
 * Entry point of the experiments jar ({@code scripts/experiments.cmd} / {@code .sh}): runs seeds ×
 * scenarios × policies on one scenario set and writes the results.
 *
 * <p>Outputs, under {@code --out} (default {@code docs}), named by {@code --report} (default
 * {@code baselines}): {@code results/<report>-<set>-runs.csv}, {@code results/<report>-<set>-summary.csv},
 * {@code charts/<report>-<set>-<scenario>.png} and the generated section of {@code RESULTS.md}. Exit code 0 when every run is clean, 1 when an invariant
 * was broken (nothing is written), 2 on bad arguments.
 */
public final class ExperimentsMain {

    static final String USAGE = """
            usage: experiments [--set train|holdout] [--policies all|<routing>+<resolver>[+cascade],...] [--seeds N]
                               [--only <scenario>,...] [--report <name>] [--intents N] [--threads N]
                               [--scenarios <dir>] [--out <dir>] [--detector <file>] [--ope-log <policy>] [--help]
                   experiments --set train --tune [--seeds N] [--intents N] [--threads N] [--scenarios <dir>]
                               [--out <dir>] [--detector <file>]
              routing: static, wrr, swsr, ts, ts-pa (pending-aware), ts-lambda (λ-penalty ablation);
                       ts, ts-pa and ts-lambda take -k<κ> for the status-check cost term, e.g. ts-pa-k0.25;
                       add -elim for outage elimination, e.g. ts-elim
              resolver: schedule, naive (bypasses NPCI limits), voi (value-of-information check allocator),
                        voi-u (urgency-only ablation); voi and voi-u need ts, ts-pa or ts-lambda routing and spend
                        a budget equal to ts+schedule's checks on the same scenario and seed (ts+schedule must be
                        listed); add @<percent> to scale it, e.g. ts-pa+voi@75
              +cascade: a technical decline cascades once to an untried PSP within 60 s of the first attempt
              --only runs just the named scenarios of the set; --report names the outputs (default baselines)
              --intents overrides each scenario's expected intents (quick runs)
              --detector is the frozen outage-detector config (default config/detector.yaml); every run reads it
              --tune (train only) tunes the detector thresholds and writes that file (default 20 seeds, 200000 intents)
              --ope-log names the logging policy for off-policy evaluation (one of --policies, one attempt per
                        intent); every other policy must be static or wrr routing and is a target run online
            """;

    /**
     * Parsed command line; {@code seeds} 0 and {@code intents} 0 mean not given (1 seed and each scenario's
     * intents, or the tuning defaults); {@code only} empty runs every scenario.
     */
    record Options(String set, String policies, int seeds, long intents, int threads, Path scenarios, Path out,
            List<String> only, String report, boolean help, boolean tune, Path detector, String opeLog) {

        int seedCount() {
            return seeds > 0 ? seeds : tune ? Tuning.DEFAULT_SEEDS : 1;
        }

        long intentCount() {
            return intents > 0 ? intents : tune ? Tuning.DEFAULT_INTENTS : 0;
        }
    }

    static final String DEFAULT_REPORT = "baselines";

    private ExperimentsMain() {}

    public static void main(String[] args) {
        System.exit(run(args, System.out, System.err));
    }

    /** Runs with the given arguments and returns the process exit code. */
    static int run(String[] args, PrintStream out, PrintStream err) {
        Options options;
        List<Policies.Spec> policies;
        Policies.Spec opeLog;
        try {
            options = parse(List.of(args));
            policies = Policies.parseList(options.policies());
            opeLog = options.opeLog() == null ? null : Policies.parse(options.opeLog());
            if (opeLog != null) {
                ExperimentRunner.Ope.of(opeLog, policies);
            }
        } catch (IllegalArgumentException e) {
            err.println("error: " + e.getMessage());
            err.print(USAGE);
            return 2;
        }
        if (options.help()) {
            out.print(USAGE);
            return 0;
        }
        if (options.tune()) {
            return tune(options, out, err);
        }
        DetectorSettings detector;
        try {
            detector = DetectorSettings.load(options.detector());
        } catch (IllegalArgumentException e) {
            err.println("error: " + e.getMessage());
            return 2;
        }
        ExperimentRunner.Config config = new ExperimentRunner.Config(options.set(), policies, options.seedCount(),
                options.intentCount(), options.threads(), options.scenarios(), options.only(), detector, opeLog);
        out.printf(Locale.ROOT, "experiments: set %s, policies %s, seeds 1..%d, %s, %d threads, detector %s%n",
                options.set(), policies.stream().map(Policies.Spec::name).toList(), options.seedCount(),
                options.intents() > 0 ? options.intents() + " intents per run" : "scenario intents", options.threads(),
                detector.describe());
        long started = System.nanoTime(); // console only
        ExperimentRunner.Outcome outcome;
        try {
            outcome = ExperimentRunner.run(config, out);
        } catch (IllegalArgumentException e) {
            err.println("error: " + e.getMessage());
            return 2;
        }
        if (!outcome.failures().isEmpty()) {
            err.printf(Locale.ROOT, "FAIL: %d run(s) broke invariants; no results written.%n%n",
                    outcome.failures().size());
            outcome.failures().stream().limit(5).forEach(err::println);
            return 1;
        }

        String label = options.report() + "-" + options.set();
        Path out1 = options.out();
        ResultsWriter.write(out1.resolve("results").resolve(label + "-runs.csv"), ResultsWriter.runsCsv(outcome.runs()));
        ResultsWriter.write(out1.resolve("results").resolve(label + "-summary.csv"),
                ResultsWriter.summaryCsv(outcome.scenarios(), policies, outcome.runs()));
        Charts.write(out1.resolve("charts"), label, options.set(), outcome.scenarios(), policies, outcome.runs());
        if (AllocatorReport.applies(policies)) {
            AllocatorReport.charts(out1.resolve("charts"), label, options.set(), outcome.scenarios(), policies,
                    outcome.runs(), options.seedCount());
        }
        if (FeedbackCostReport.applies(policies)) {
            FeedbackCostReport.charts(out1.resolve("charts"), label, options.set(), outcome.scenarios(), policies,
                    outcome.runs(), options.seedCount());
        }
        String opeSection = "";
        if (opeLog != null) {
            ExperimentRunner.Ope ope = ExperimentRunner.Ope.of(opeLog, policies);
            ResultsWriter.write(out1.resolve("results").resolve(label + "-ope.csv"),
                    OpeReport.csv(outcome.scenarios(), ope, outcome.ope(), options.seedCount()));
            OpeReport.charts(out1.resolve("charts"), label, options.set(), outcome.scenarios(), ope, outcome.ope(),
                    options.seedCount());
            opeSection = OpeReport.markdown(label, outcome.scenarios(), ope, outcome.ope(), options.seedCount(),
                    "charts");
        }
        String section = ResultsWriter.markdown(label, ResultsWriter.title(options.report(), options.set()),
                command(options), options.set(), outcome.scenarios(), policies, outcome.runs(), options.seedCount(),
                "charts", detector, opeSection);
        Path results = out1.resolve("RESULTS.md");
        ResultsWriter.write(results, ResultsWriter.replaceSection(ResultsWriter.read(results), label, section));

        out.println();
        out.print(section);
        out.printf(Locale.ROOT, "%nPASS: %d runs clean (limit-bypassing policies: R4/R5 reported). Wrote %s, "
                + "%s/results, %s/charts in %.0f s.%n", outcome.runs().size(), results, out1, out1,
                (System.nanoTime() - started) / 1e9);
        return 0;
    }

    /** {@code --tune}: tunes the detector on train, writes the frozen file and a RESULTS.md section. */
    static int tune(Options options, PrintStream out, PrintStream err) {
        out.printf(Locale.ROOT, "tuning: set train, %s with %d shadow detectors, seeds 1..%d, %d intents per run,"
                + " %d threads%n", Tuning.POLICY, Tuning.grid().size(), options.seedCount(), options.intentCount(),
                options.threads());
        long started = System.nanoTime(); // console only
        Tuning.Result result;
        try {
            result = Tuning.run(options.scenarios(), options.seedCount(), options.intentCount(), options.threads(),
                    Tuning.grid(), out);
        } catch (IllegalArgumentException e) {
            err.println("error: " + e.getMessage());
            return 2;
        }
        if (!result.failures().isEmpty()) {
            err.printf(Locale.ROOT, "FAIL: %d run(s) broke invariants; nothing written.%n%n", result.failures().size());
            result.failures().stream().limit(5).forEach(err::println);
            return 1;
        }
        DetectorSettings frozen = new DetectorSettings(result.best().config(), DetectorSettings.PROBE_SHARE,
                String.format(Locale.ROOT, "scenarios/train, %s, seeds 1-%d, %d intents", Tuning.POLICY,
                        options.seedCount(), options.intentCount()));
        frozen.write(options.detector());
        String label = "detector-tuning-train";
        String section = Tuning.markdown(label, command(options), result, options.seedCount(), options.intentCount(),
                frozen);
        Path results = options.out().resolve("RESULTS.md");
        ResultsWriter.write(results, ResultsWriter.replaceSection(ResultsWriter.read(results), label, section));
        out.println();
        out.print(section);
        out.printf(Locale.ROOT, "%nPASS: %d runs clean. Frozen %s (%s). Wrote %s in %.0f s.%n", result.runs(),
                options.detector(), frozen.describe(), results, (System.nanoTime() - started) / 1e9);
        return 0;
    }

    /** The command that reproduces the run, as written in the report. */
    static String command(Options o) {
        if (o.tune()) {
            StringBuilder b = new StringBuilder("scripts\\experiments.cmd --set train --tune");
            if (o.seeds() > 0) {
                b.append(" --seeds ").append(o.seeds());
            }
            if (o.intents() > 0) {
                b.append(" --intents ").append(o.intents());
            }
            return b.toString();
        }
        StringBuilder b = new StringBuilder("scripts\\experiments.cmd --set ").append(o.set()).append(" --policies ")
                .append(o.policies()).append(" --seeds ").append(o.seedCount());
        if (!o.only().isEmpty()) {
            b.append(" --only ").append(String.join(",", o.only()));
        }
        if (!o.report().equals(DEFAULT_REPORT)) {
            b.append(" --report ").append(o.report());
        }
        if (o.intents() > 0) {
            b.append(" --intents ").append(o.intents());
        }
        if (o.opeLog() != null) {
            b.append(" --ope-log ").append(o.opeLog());
        }
        return b.toString();
    }

    static Options parse(List<String> args) {
        String set = "holdout";
        String policies = "all";
        int seeds = 0;
        long intents = 0;
        boolean tune = false;
        boolean policiesGiven = false;
        boolean onlyOrReportGiven = false;
        Path detector = DetectorSettings.DEFAULT_FILE;
        int threads = Runtime.getRuntime().availableProcessors();
        Path scenarios = Path.of("scenarios");
        Path out = Path.of("docs");
        List<String> only = List.of();
        String report = DEFAULT_REPORT;
        String opeLog = null;
        boolean help = false;
        List<String> rest = new ArrayList<>(args);
        while (!rest.isEmpty()) {
            String flag = rest.removeFirst();
            switch (flag) {
                case "--set" -> {
                    set = value(flag, rest);
                    if (!set.equals("train") && !set.equals("holdout")) {
                        throw new IllegalArgumentException("--set must be train or holdout, was " + set);
                    }
                }
                case "--policies" -> {
                    policies = value(flag, rest);
                    policiesGiven = true;
                }
                case "--seeds" -> seeds = (int) number(flag, value(flag, rest), 1, 10_000);
                case "--intents" -> intents = number(flag, value(flag, rest), 1, 100_000_000);
                case "--threads" -> threads = (int) number(flag, value(flag, rest), 1, 1_024);
                case "--scenarios" -> scenarios = Path.of(value(flag, rest));
                case "--out" -> out = Path.of(value(flag, rest));
                case "--only" -> {
                    onlyOrReportGiven = true;
                    only = List.copyOf(new LinkedHashSet<>(Arrays.stream(value(flag, rest).split(","))
                            .map(String::trim).filter(n -> !n.isEmpty()).toList()));
                    if (only.isEmpty()) {
                        throw new IllegalArgumentException("--only needs at least one scenario name");
                    }
                }
                case "--report" -> {
                    onlyOrReportGiven = true;
                    report = value(flag, rest);
                    if (!report.matches("[a-z0-9]+(-[a-z0-9]+)*")) {
                        throw new IllegalArgumentException("--report must be lower-case words joined by '-', was "
                                + report);
                    }
                }
                case "--tune" -> tune = true;
                case "--detector" -> detector = Path.of(value(flag, rest));
                case "--ope-log" -> {
                    onlyOrReportGiven = true;
                    opeLog = value(flag, rest);
                }
                case "--help", "-h" -> help = true;
                default -> throw new IllegalArgumentException("unknown argument " + flag);
            }
        }
        if (tune && !set.equals("train")) {
            throw new IllegalArgumentException("--tune runs on --set train only; holdout runs read the frozen "
                    + "detector config");
        }
        if (tune && (policiesGiven || onlyOrReportGiven)) {
            throw new IllegalArgumentException("--tune always runs " + Tuning.POLICY
                    + " on every train scenario; drop --policies, --only, --report and --ope-log");
        }
        return new Options(set, policies, seeds, intents, threads, scenarios, out, only, report, help, tune,
                detector, opeLog);
    }

    private static long number(String flag, String raw, long min, long max) {
        long value;
        try {
            value = Long.parseLong(raw);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(flag + " must be an integer, was " + raw);
        }
        if (value < min || value > max) {
            throw new IllegalArgumentException(flag + " must be between " + min + " and " + max + ", was " + raw);
        }
        return value;
    }

    private static String value(String flag, List<String> rest) {
        if (rest.isEmpty() || rest.getFirst().startsWith("--")) {
            throw new IllegalArgumentException(flag + " needs a value");
        }
        return rest.removeFirst();
    }
}
