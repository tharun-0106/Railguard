package io.railguard.experiments;

import io.railguard.sim.run.SimulationResult;
import io.railguard.sim.run.SimulationRunner;
import io.railguard.sim.scenario.Scenario;
import io.railguard.sim.scenario.ScenarioException;
import io.railguard.sim.scenario.ScenarioLoader;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Runs one scenario with one seed and prints the calibration report, the results hash and the wall
 * time ({@code scripts/simulate.cmd} / {@code .sh}). Exit code 0 when calibration passes, 1 when it
 * fails, 2 on bad arguments or an invalid scenario.
 */
public final class SimulateMain {

    static final String USAGE = """
            usage: simulate --scenario <file.yaml> [--seed N] [--intents N] [--help]
            """;

    /** Parsed command line; {@code intents} is 0 to keep the scenario's value. */
    record Options(Path scenario, long seed, long intents, boolean help) {}

    private SimulateMain() {}

    public static void main(String[] args) {
        System.exit(run(args, System.out, System.err));
    }

    static int run(String[] args, PrintStream out, PrintStream err) {
        Options options;
        try {
            options = parse(List.of(args));
        } catch (IllegalArgumentException e) {
            err.println("error: " + e.getMessage());
            err.print(USAGE);
            return 2;
        }
        if (options.help()) {
            out.print(USAGE);
            return 0;
        }
        Scenario scenario;
        try {
            scenario = new ScenarioLoader().load(options.scenario());
        } catch (ScenarioException e) {
            err.println("error: " + e.getMessage());
            return 2;
        }
        if (options.intents() > 0) {
            scenario = scenario.withIntents(options.intents());
        }

        // Wall time is for the report only; it never enters a result.
        long started = System.nanoTime();
        SimulationResult result = SimulationRunner.run(scenario, options.seed());
        double seconds = (System.nanoTime() - started) / 1e9;

        out.printf(Locale.ROOT, "scenario %s (%s), seed %d, %d h simulated%n",
                scenario.name(), options.scenario(), options.seed(), scenario.durationHours());
        out.printf(Locale.ROOT, "intents %d (expected %d), events %d%n",
                result.intents(), scenario.intents(), result.events());
        out.print(result.calibration().render());
        out.printf(Locale.ROOT, "%nwall time %.1f s (%.0f intents/s)%n", seconds, result.intents() / seconds);
        out.printf(Locale.ROOT, "results sha256 %s (%d records)%n", result.resultsSha256(), result.records());
        return result.calibration().passed() ? 0 : 1;
    }

    static Options parse(List<String> args) {
        Path scenario = null;
        long seed = 1;
        long intents = 0;
        boolean help = false;
        List<String> rest = new ArrayList<>(args);
        while (!rest.isEmpty()) {
            String flag = rest.removeFirst();
            switch (flag) {
                case "--scenario" -> scenario = Path.of(value(flag, rest));
                case "--seed" -> seed = number(flag, value(flag, rest), Long.MIN_VALUE);
                case "--intents" -> intents = number(flag, value(flag, rest), 1);
                case "--help", "-h" -> help = true;
                default -> throw new IllegalArgumentException("unknown argument " + flag);
            }
        }
        if (scenario == null && !help) {
            throw new IllegalArgumentException("--scenario is required");
        }
        return new Options(scenario, seed, intents, help);
    }

    private static long number(String flag, String raw, long min) {
        long value;
        try {
            value = Long.parseLong(raw);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(flag + " must be an integer, was " + raw);
        }
        if (value < min) {
            throw new IllegalArgumentException(flag + " must be at least " + min + ", was " + raw);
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
