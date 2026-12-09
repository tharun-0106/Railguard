package io.railguard.experiments;

import io.railguard.sim.audit.AuditReport;
import io.railguard.sim.audit.Invariant;
import io.railguard.sim.run.SimulationResult;
import io.railguard.sim.run.SimulationRunner;
import io.railguard.sim.scenario.Incident;
import io.railguard.sim.scenario.Scenario;
import io.railguard.sim.scenario.ScenarioException;
import io.railguard.sim.scenario.ScenarioLoader;
import io.railguard.sim.truth.GroundTruth;
import io.railguard.sim.world.FixedPspRouter;
import io.railguard.sim.world.ObservationListener;
import io.railguard.sim.world.SimRouter;
import io.railguard.sim.world.UniformRouter;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * Runs every scenario of a set with a trivial router and audits invariants R1–R8 ({@code
 * scripts/audit.cmd} / {@code .sh}). Each (scenario, seed) runs twice so R6 compares the two results
 * hashes. Prints one row per run, then the incident windows described from ground truth. Exit code 0
 * when every run is clean, 1 when any invariant is violated, 2 on bad arguments or scenarios.
 */
public final class AuditMain {

    static final String USAGE = """
            usage: audit [--set all|train|holdout] [--seeds N] [--intents N] [--router fixed:<psp>|uniform]
                         [--dir <scenarios directory>] [--help]
            """;

    private static final DateTimeFormatter HHMM = DateTimeFormatter.ofPattern("HH:mm");

    /** Parsed command line; {@code intents} is 0 to keep each scenario's value. */
    record Options(String set, int seeds, long intents, String router, Path dir, boolean help) {}

    /** One scenario to run: its set ({@code baseline}, {@code train} or {@code holdout}) and content. */
    record Entry(String set, Scenario scenario) {}

    private AuditMain() {}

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
        List<Entry> entries;
        try {
            entries = load(options);
        } catch (ScenarioException | IllegalArgumentException e) {
            err.println("error: " + e.getMessage());
            return 2;
        }
        SimRouter.Factory router;
        try {
            router = routerFactory(options.router(), entries.getFirst().scenario());
        } catch (IllegalArgumentException e) {
            err.println("error: " + e.getMessage());
            return 2;
        }

        long started = System.nanoTime(); // wall time for the report only
        out.printf(Locale.ROOT, "audit: set %s, seeds 1..%d, router %s, %s%n%n", options.set(), options.seeds(),
                options.router(), options.intents() > 0 ? options.intents() + " intents per run" : "scenario intents");
        out.printf(Locale.ROOT, "%-8s %-20s %4s %9s %9s %7s  %s  %-12s %s%n", "set", "scenario", "seed", "intents",
                "attempts", "checks", "R1 R2 R3 R4 R5 R6 R7 R8", "sha256", "result");
        int runs = 0;
        int failed = 0;
        List<String> failures = new ArrayList<>();
        List<String> windows = new ArrayList<>();
        for (Entry entry : entries) {
            for (int seed = 1; seed <= options.seeds(); seed++) {
                SimulationResult first = SimulationRunner.run(entry.scenario(), seed, router, ObservationListener.NONE);
                SimulationResult second = SimulationRunner.run(entry.scenario(), seed, router, ObservationListener.NONE);
                AuditReport audit = first.audit().withDeterminism(first.resultsSha256(), second.resultsSha256());
                runs++;
                StringBuilder counts = new StringBuilder();
                for (Invariant inv : Invariant.values()) {
                    counts.append(String.format(Locale.ROOT, "%-3d", audit.count(inv)));
                }
                out.printf(Locale.ROOT, "%-8s %-20s %4d %9d %9d %7d  %s %-12s %s%n", entry.set(),
                        entry.scenario().name(), seed, first.intents(), first.attempts(), first.statusChecks(),
                        counts, first.resultsSha256().substring(0, 12), audit.passed() ? "PASS" : "FAIL");
                if (!audit.passed()) {
                    failed++;
                    failures.add(entry.set() + "/" + entry.scenario().name() + " seed " + seed + ":\n" + audit.render());
                }
                if (seed == 1) {
                    windows.addAll(describeIncidents(entry, first.groundTruth()));
                }
            }
        }
        out.println();
        if (!windows.isEmpty()) {
            out.println("Incident windows, ground truth (seed 1): success probability of an attempt on the incident's");
            out.println("targets (PSPs equally weighted, traffic-weighted over its methods and banks), mean and minimum");
            out.println("over the window's minutes, against the same targets over the rest of the day.");
            out.printf(Locale.ROOT, "%-8s %-20s %-26s %-13s %9s %9s %9s%n", "set", "scenario", "incident", "window",
                    "in (mean)", "in (min)", "outside");
            windows.forEach(out::println);
            out.println();
        }
        failures.forEach(out::println);
        double seconds = (System.nanoTime() - started) / 1e9;
        out.printf(Locale.ROOT, "%s: %d runs (each run twice for R6), %d failed; wall time %.0f s%n",
                failed == 0 ? "PASS" : "FAIL", runs, failed, seconds);
        return failed == 0 ? 0 : 1;
    }

    static List<String> describeIncidents(Entry entry, GroundTruth truth) {
        Scenario s = entry.scenario();
        List<String> rows = new ArrayList<>();
        for (Incident incident : s.incidents()) {
            double inSum = 0;
            double inMin = 1;
            int inN = 0;
            double outSum = 0;
            int outN = 0;
            for (int m = 0; m < truth.minutes(); m++) {
                long t = truth.startMillis() + m * 60_000L;
                double p = truth.meanSuccessProbability(incident.psps(), incident.methods(), incident.banks(), t);
                if (t >= incident.startMillis() && t < incident.endMillis()) {
                    inSum += p;
                    inMin = Math.min(inMin, p);
                    inN++;
                } else if (!insideAnyIncident(s, t)) {
                    outSum += p;
                    outN++;
                }
            }
            var offset = s.startTime().getOffset();
            String window = HHMM.format(Instant.ofEpochMilli(incident.startMillis()).atOffset(offset)) + "-"
                    + HHMM.format(Instant.ofEpochMilli(incident.endMillis()).atOffset(offset));
            rows.add(String.format(Locale.ROOT, "%-8s %-20s %-26s %-13s %8.1f%% %8.1f%% %8.1f%%", entry.set(), s.name(),
                    incident.name(), window, 100 * inSum / inN, 100 * inMin, 100 * outSum / outN));
        }
        return rows;
    }

    private static boolean insideAnyIncident(Scenario s, long t) {
        return s.incidents().stream().anyMatch(i -> t >= i.startMillis() && t < i.endMillis());
    }

    static List<Entry> load(Options options) {
        ScenarioLoader loader = new ScenarioLoader();
        List<Entry> entries = new ArrayList<>();
        if (options.set().equals("all")) {
            entries.add(new Entry("baseline", withIntents(loader.load(options.dir().resolve("baseline.yaml")), options)));
        }
        for (String set : List.of("train", "holdout")) {
            if (!options.set().equals("all") && !options.set().equals(set)) {
                continue;
            }
            Path dir = options.dir().resolve(set);
            if (!Files.isDirectory(dir)) {
                throw new IllegalArgumentException("no scenario directory " + dir);
            }
            try (Stream<Path> files = Files.list(dir)) {
                for (Path file : files.filter(f -> f.toString().endsWith(".yaml")).sorted().toList()) {
                    entries.add(new Entry(set, withIntents(loader.load(file), options)));
                }
            } catch (IOException e) {
                throw new IllegalArgumentException("cannot list " + dir + ": " + e.getMessage(), e);
            }
        }
        if (entries.isEmpty()) {
            throw new IllegalArgumentException("no scenarios found under " + options.dir());
        }
        return entries;
    }

    private static Scenario withIntents(Scenario s, Options options) {
        return options.intents() > 0 ? s.withIntents(options.intents()) : s;
    }

    static SimRouter.Factory routerFactory(String spec, Scenario scenario) {
        if (spec.equals("uniform")) {
            return UniformRouter.factory();
        }
        if (spec.startsWith("fixed:")) {
            String psp = spec.substring("fixed:".length());
            List<String> psps = scenario.psps().stream().map(Scenario.PspSpec::id).toList();
            if (!psps.contains(psp)) {
                throw new IllegalArgumentException("--router fixed: unknown PSP " + psp + "; scenarios have " + psps);
            }
            return FixedPspRouter.factory(psp);
        }
        throw new IllegalArgumentException("--router must be fixed:<psp> or uniform, was " + spec);
    }

    static Options parse(List<String> args) {
        String set = "all";
        int seeds = 1;
        long intents = 0;
        String router = "fixed:psp-a";
        Path dir = Path.of("scenarios");
        boolean help = false;
        List<String> rest = new ArrayList<>(args);
        while (!rest.isEmpty()) {
            String flag = rest.removeFirst();
            switch (flag) {
                case "--set" -> {
                    set = value(flag, rest);
                    if (!List.of("all", "train", "holdout").contains(set)) {
                        throw new IllegalArgumentException("--set must be all, train or holdout, was " + set);
                    }
                }
                case "--seeds" -> seeds = (int) number(flag, value(flag, rest), 1, 10_000);
                case "--intents" -> intents = number(flag, value(flag, rest), 1, Long.MAX_VALUE);
                case "--router" -> router = value(flag, rest);
                case "--dir" -> dir = Path.of(value(flag, rest));
                case "--help", "-h" -> help = true;
                default -> throw new IllegalArgumentException("unknown argument " + flag);
            }
        }
        return new Options(set, seeds, intents, router, dir, help);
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
