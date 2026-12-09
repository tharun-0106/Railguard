package io.railguard.experiments;

import java.io.PrintStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Entry point of the experiments jar ({@code scripts/experiments.cmd} / {@code .sh}): runs seeds ×
 * scenarios × policies on one scenario set and writes the results.
 *
 * <p>Outputs, under {@code --out} (default {@code docs}): {@code results/baselines-<set>-runs.csv},
 * {@code results/baselines-<set>-summary.csv}, {@code charts/baselines-<set>-<scenario>.png} and the
 * generated section of {@code RESULTS.md}. Exit code 0 when every run is clean, 1 when an invariant
 * was broken (nothing is written), 2 on bad arguments.
 */
public final class ExperimentsMain {

    static final String USAGE = """
            usage: experiments [--set train|holdout] [--policies all|<routing>+<resolver>,...] [--seeds N]
                               [--intents N] [--threads N] [--scenarios <dir>] [--out <dir>] [--help]
              routing: static, wrr, swsr, ts; resolver: schedule, naive (bypasses NPCI limits)
              --intents overrides each scenario's expected intents (quick runs); --tune is not available yet
            """;

    /** Parsed command line; {@code intents} 0 keeps each scenario's value. */
    record Options(String set, String policies, int seeds, long intents, int threads, Path scenarios, Path out,
            boolean help) {}

    private ExperimentsMain() {}

    public static void main(String[] args) {
        System.exit(run(args, System.out, System.err));
    }

    /** Runs with the given arguments and returns the process exit code. */
    static int run(String[] args, PrintStream out, PrintStream err) {
        Options options;
        List<Policies.Spec> policies;
        try {
            options = parse(List.of(args));
            policies = Policies.parseList(options.policies());
        } catch (IllegalArgumentException e) {
            err.println("error: " + e.getMessage());
            err.print(USAGE);
            return 2;
        }
        if (options.help()) {
            out.print(USAGE);
            return 0;
        }
        ExperimentRunner.Config config = new ExperimentRunner.Config(options.set(), policies, options.seeds(),
                options.intents(), options.threads(), options.scenarios());
        out.printf(Locale.ROOT, "experiments: set %s, policies %s, seeds 1..%d, %s, %d threads%n", options.set(),
                policies.stream().map(Policies.Spec::name).toList(), options.seeds(),
                options.intents() > 0 ? options.intents() + " intents per run" : "scenario intents", options.threads());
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

        String label = "baselines-" + options.set();
        Path out1 = options.out();
        ResultsWriter.write(out1.resolve("results").resolve(label + "-runs.csv"), ResultsWriter.runsCsv(outcome.runs()));
        ResultsWriter.write(out1.resolve("results").resolve(label + "-summary.csv"),
                ResultsWriter.summaryCsv(outcome.scenarios(), policies, outcome.runs()));
        Charts.write(out1.resolve("charts"), label, options.set(), outcome.scenarios(), policies, outcome.runs());
        String section = ResultsWriter.markdown(label, command(options), options.set(), outcome.scenarios(), policies,
                outcome.runs(), options.seeds(), "charts");
        Path results = out1.resolve("RESULTS.md");
        ResultsWriter.write(results, ResultsWriter.replaceSection(ResultsWriter.read(results), label, section));

        out.println();
        out.print(section);
        out.printf(Locale.ROOT, "%nPASS: %d runs clean (limit-bypassing policies: R4/R5 reported). Wrote %s, "
                + "%s/results, %s/charts in %.0f s.%n", outcome.runs().size(), results, out1, out1,
                (System.nanoTime() - started) / 1e9);
        return 0;
    }

    /** The command that reproduces the run, as written in the report. */
    static String command(Options o) {
        StringBuilder b = new StringBuilder("scripts\\experiments.cmd --set ").append(o.set()).append(" --policies ")
                .append(o.policies()).append(" --seeds ").append(o.seeds());
        if (o.intents() > 0) {
            b.append(" --intents ").append(o.intents());
        }
        return b.toString();
    }

    static Options parse(List<String> args) {
        String set = "holdout";
        String policies = "all";
        int seeds = 1;
        long intents = 0;
        int threads = Runtime.getRuntime().availableProcessors();
        Path scenarios = Path.of("scenarios");
        Path out = Path.of("docs");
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
                case "--policies" -> policies = value(flag, rest);
                case "--seeds" -> seeds = (int) number(flag, value(flag, rest), 1, 10_000);
                case "--intents" -> intents = number(flag, value(flag, rest), 1, 100_000_000);
                case "--threads" -> threads = (int) number(flag, value(flag, rest), 1, 1_024);
                case "--scenarios" -> scenarios = Path.of(value(flag, rest));
                case "--out" -> out = Path.of(value(flag, rest));
                case "--tune" -> throw new IllegalArgumentException(
                        "--tune: nothing to tune yet (thresholds arrive with the outage detector)");
                case "--help", "-h" -> help = true;
                default -> throw new IllegalArgumentException("unknown argument " + flag);
            }
        }
        return new Options(set, policies, seeds, intents, threads, scenarios, out, help);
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
