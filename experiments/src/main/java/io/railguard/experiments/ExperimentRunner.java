package io.railguard.experiments;

import io.railguard.core.health.CusumDetector;
import io.railguard.sim.audit.AuditReport;
import io.railguard.sim.audit.Invariant;
import io.railguard.sim.run.SimulationResult;
import io.railguard.sim.run.SimulationRunner;
import io.railguard.sim.scenario.Scenario;
import io.railguard.sim.scenario.ScenarioLoader;
import io.railguard.sim.world.ObservationListener;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

/**
 * Runs seeds × scenarios × policies. Runs execute in parallel on a fixed pool, but each run is a
 * single-threaded deterministic simulation, and results are returned in (scenario, policy, seed)
 * order whatever the thread count, so the reports are byte-identical for any {@code threads}.
 *
 * <p>Every run is audited. A run that breaks an invariant is a failure, except R4/R5 violations of a
 * policy that bypasses NPCI limits by design (the naive poller), which are reported as a metric.
 * Seed 1 of every (scenario, policy) runs twice and must give the same results hash (R6).
 */
public final class ExperimentRunner {

    /**
     * @param set         {@code train} or {@code holdout}
     * @param intents     expected intents per run, or 0 to keep each scenario's value
     * @param scenarioDir directory holding {@code train/} and {@code holdout/}
     * @param only        scenario names to run, in the set's order; empty for every scenario in the set
     * @param detector    the frozen outage-detector configuration every run uses
     */
    public record Config(String set, List<Policies.Spec> policies, int seeds, long intents, int threads,
            Path scenarioDir, List<String> only, DetectorSettings detector) {
        public Config {
            policies = List.copyOf(policies);
            only = List.copyOf(only);
            Objects.requireNonNull(detector, "detector");
            if (seeds <= 0 || threads <= 0 || intents < 0) {
                throw new IllegalArgumentException("seeds and threads must be positive, intents non-negative");
            }
        }

        /** Every scenario in the set. */
        public Config(String set, List<Policies.Spec> policies, int seeds, long intents, int threads,
                Path scenarioDir, DetectorSettings detector) {
            this(set, policies, seeds, intents, threads, scenarioDir, List.of(), detector);
        }
    }

    /** All runs in order, the scenarios they used, and any invariant failures (empty when clean). */
    public record Outcome(List<Scenario> scenarios, List<RunSummary> runs, List<String> failures) {}

    private record Task(int scenario, int policy, long seed) {}

    private record Done(RunSummary summary, String failure) {}

    private ExperimentRunner() {}

    public static Outcome run(Config config, PrintStream progress) {
        List<Scenario> scenarios = select(load(config.scenarioDir().resolve(config.set()), config.intents()),
                config.only());
        List<Task> tasks = new ArrayList<>();
        for (int s = 0; s < scenarios.size(); s++) {
            for (int p = 0; p < config.policies().size(); p++) {
                for (long seed = 1; seed <= config.seeds(); seed++) {
                    tasks.add(new Task(s, p, seed));
                }
            }
        }
        AtomicInteger done = new AtomicInteger();
        long started = System.nanoTime(); // wall time for progress output only
        List<Done> results = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(config.threads())) {
            List<Future<Done>> futures = new ArrayList<>();
            for (Task t : tasks) {
                futures.add(pool.submit(() -> {
                    Done d = runOne(config.set(), scenarios.get(t.scenario()), config.policies().get(t.policy()),
                            t.seed(), config.detector());
                    int n = done.incrementAndGet();
                    if (n % Math.max(1, tasks.size() / 20) == 0 || n == tasks.size()) {
                        synchronized (progress) {
                            progress.printf(Locale.ROOT, "  %d/%d runs, %.0f s%n", n, tasks.size(),
                                    (System.nanoTime() - started) / 1e9);
                        }
                    }
                    return d;
                }));
            }
            for (Future<Done> f : futures) {
                results.add(f.get());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", e);
        } catch (ExecutionException e) {
            throw new IllegalStateException("a run failed: " + e.getCause(), e.getCause());
        }
        List<RunSummary> runs = results.stream().map(Done::summary).toList();
        List<String> failures = results.stream().map(Done::failure).filter(f -> f != null).toList();
        return new Outcome(scenarios, runs, failures);
    }

    static Done runOne(String set, Scenario scenario, Policies.Spec spec, long seed, DetectorSettings detector) {
        Policies.RouterSetup setup = Policies.RouterSetup.of(scenario);
        List<Policies.Instruments> routers = new ArrayList<>(1);
        List<CusumDetector.Config> detectors = List.of(detector.detector());
        SimulationResult result = SimulationRunner.run(scenario, seed,
                Policies.factory(spec, setup, detectors, detector.probeShare(), routers::add),
                ObservationListener.NONE);
        AuditReport audit = result.audit();
        if (seed == 1) {
            SimulationResult again = SimulationRunner.run(scenario, seed,
                    Policies.factory(spec, setup, detectors, detector.probeShare(), r -> {}),
                    ObservationListener.NONE);
            audit = audit.withDeterminism(result.resultsSha256(), again.resultsSha256());
        }
        String failure = failure(set + "/" + scenario.name() + " " + spec.name() + " seed " + seed, spec, audit);
        return new Done(RunSummary.of(set, scenario, spec, seed, result, routers.getFirst()), failure);
    }

    /** Whether a run breaks invariants beyond what its policy is allowed to; null when clean. */
    static String failure(String where, Policies.Spec spec, AuditReport audit) {
        if (spec.bypassesLimits()) {
            for (Invariant inv : Invariant.values()) {
                if (inv != Invariant.R4 && inv != Invariant.R5 && audit.count(inv) > 0) {
                    return where + " (limit-bypassing policy) broke " + inv + ":\n" + audit.render();
                }
            }
            return null;
        }
        return audit.passed() ? null : where + ":\n" + audit.render();
    }

    /** The scenarios named in {@code only} (all when empty), in their original order; unknown names fail. */
    static List<Scenario> select(List<Scenario> scenarios, List<String> only) {
        if (only.isEmpty()) {
            return scenarios;
        }
        List<String> known = scenarios.stream().map(Scenario::name).toList();
        for (String name : only) {
            if (!known.contains(name)) {
                throw new IllegalArgumentException("unknown scenario " + name + "; known: " + known);
            }
        }
        return scenarios.stream().filter(s -> only.contains(s.name())).toList();
    }

    /** Every {@code *.yaml} in the directory, sorted by file name. */
    static List<Scenario> load(Path dir, long intents) {
        if (!Files.isDirectory(dir)) {
            throw new IllegalArgumentException("no scenario directory " + dir);
        }
        ScenarioLoader loader = new ScenarioLoader();
        List<Scenario> scenarios = new ArrayList<>();
        try (Stream<Path> files = Files.list(dir)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".yaml")).sorted().toList()) {
                Scenario s = loader.load(file);
                scenarios.add(intents > 0 ? s.withIntents(intents) : s);
            }
        } catch (IOException e) {
            throw new IllegalArgumentException("cannot list " + dir + ": " + e.getMessage(), e);
        }
        if (scenarios.isEmpty()) {
            throw new IllegalArgumentException("no scenarios in " + dir);
        }
        return scenarios;
    }
}
