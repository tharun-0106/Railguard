package io.railguard.experiments;

import io.railguard.core.health.CusumDetector;
import io.railguard.core.resolution.BudgetedResolver;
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
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * Runs seeds × scenarios × policies. Runs execute in parallel on a fixed pool, but each run is a
 * single-threaded deterministic simulation, and results are returned in (scenario, policy, seed)
 * order whatever the thread count, so the reports are byte-identical for any {@code threads}.
 *
 * <p>Every run is audited. A run that breaks an invariant is a failure, except R4/R5 violations of a
 * policy that bypasses NPCI limits by design (the naive poller), which are reported as a metric.
 * Seed 1 of every (scenario, policy) runs twice and must give the same results hash (R6).
 *
 * <p>Budgeted check allocators run after every unbudgeted run, each given its percent of the
 * {@link Policies#BUDGET_REFERENCE} run's checks on the same (scenario, seed); a run that misses its
 * budget by more than {@link #BUDGET_TOLERANCE} fails the experiment (equal-budget protocol).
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

    record Done(RunSummary summary, String failure) {}

    private ExperimentRunner() {}

    /** Equal-budget tolerance (CLAUDE.md rule 5): a budgeted run spends within 1% of its budget. */
    public static final double BUDGET_TOLERANCE = 0.01;

    /**
     * A budgeted run's budget: {@code targetChecks} (its percent of the reference spend) over the
     * reference's {@code referenceIntents}, earned as {@code microCreditsPerIntent} per routed intent.
     */
    record Budget(double targetChecks, long referenceIntents, long microCreditsPerIntent) {
        static Budget of(RunSummary reference, int percent) {
            double target = reference.statusChecks() * percent / 100.0;
            return new Budget(target, reference.intents(),
                    BudgetedResolver.microCreditsPerIntent(target, reference.intents()));
        }
    }

    public static Outcome run(Config config, PrintStream progress) {
        List<Scenario> scenarios = select(load(config.scenarioDir().resolve(config.set()), config.intents()),
                config.only());
        int reference = -1;
        boolean budgeted = config.policies().stream().anyMatch(Policies.Spec::budgeted);
        for (int p = 0; p < config.policies().size(); p++) {
            if (config.policies().get(p).name().equals(Policies.BUDGET_REFERENCE)) {
                reference = p;
            }
        }
        if (budgeted && reference < 0) {
            throw new IllegalArgumentException("budgeted check allocators need the budget reference "
                    + Policies.BUDGET_REFERENCE + " in --policies");
        }
        List<Task> tasks = new ArrayList<>();
        for (int s = 0; s < scenarios.size(); s++) {
            for (int p = 0; p < config.policies().size(); p++) {
                for (long seed = 1; seed <= config.seeds(); seed++) {
                    tasks.add(new Task(s, p, seed));
                }
            }
        }
        // wave 1: every unbudgeted run (the reference among them); wave 2: budgeted runs, given the
        // reference's spend on the same (scenario, seed)
        List<Task> first = tasks.stream().filter(t -> !config.policies().get(t.policy()).budgeted()).toList();
        List<Task> second = tasks.stream().filter(t -> config.policies().get(t.policy()).budgeted()).toList();
        AtomicInteger done = new AtomicInteger();
        long started = System.nanoTime(); // wall time for progress output only
        Map<Task, Done> results = new HashMap<>(); // lookup only
        try (ExecutorService pool = Executors.newFixedThreadPool(config.threads())) {
            runWave(first, t -> runOne(config.set(), scenarios.get(t.scenario()), config.policies().get(t.policy()),
                    t.seed(), config.detector(), null), pool, results, done, tasks.size(), started, progress);
            int ref = reference;
            // wave-2 tasks read the references from a snapshot: the shared map is written while they run
            Map<Task, Done> wave1 = Map.copyOf(results);
            runWave(second, t -> {
                Policies.Spec spec = config.policies().get(t.policy());
                RunSummary refRun = wave1.get(new Task(t.scenario(), ref, t.seed())).summary();
                return runOne(config.set(), scenarios.get(t.scenario()), spec, t.seed(), config.detector(),
                        Budget.of(refRun, spec.budgetPercent()));
            }, pool, results, done, tasks.size(), started, progress);
        }
        List<RunSummary> runs = tasks.stream().map(t -> results.get(t).summary()).toList();
        List<String> failures = new ArrayList<>(tasks.stream().map(t -> results.get(t).failure())
                .filter(f -> f != null).toList());
        if (budgeted) {
            failures.addAll(budgetFailures(runs, config.set()));
        }
        return new Outcome(scenarios, runs, failures);
    }

    private static void runWave(List<Task> wave, Function<Task, Done> run, ExecutorService pool,
            Map<Task, Done> results, AtomicInteger done, int total, long started, PrintStream progress) {
        List<Future<Done>> futures = new ArrayList<>();
        for (Task t : wave) {
            futures.add(pool.submit(() -> {
                Done d = run.apply(t);
                int n = done.incrementAndGet();
                if (n % Math.max(1, total / 20) == 0 || n == total) {
                    synchronized (progress) {
                        progress.printf(Locale.ROOT, "  %d/%d runs, %.0f s%n", n, total,
                                (System.nanoTime() - started) / 1e9);
                    }
                }
                return d;
            }));
        }
        try {
            for (int i = 0; i < wave.size(); i++) {
                results.put(wave.get(i), futures.get(i).get());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", e);
        } catch (ExecutionException e) {
            throw new IllegalStateException("a run failed: " + e.getCause(), e.getCause());
        }
    }

    /**
     * The equal-budget check (DESIGN §8.4): every budgeted run spent within {@link #BUDGET_TOLERANCE}
     * of its budget, and routed the same intents as its reference.
     */
    static List<String> budgetFailures(List<RunSummary> runs, String set) {
        Map<String, RunSummary> references = new HashMap<>(); // lookup only
        for (RunSummary r : runs) {
            if (r.policy().equals(Policies.BUDGET_REFERENCE)) {
                references.put(r.scenario() + "|" + r.seed(), r);
            }
        }
        List<String> failures = new ArrayList<>();
        for (RunSummary r : runs) {
            if (Double.isNaN(r.budgetChecks())) {
                continue;
            }
            RunSummary ref = references.get(r.scenario() + "|" + r.seed());
            String where = set + "/" + r.scenario() + " " + r.policy() + " seed " + r.seed();
            if (ref == null || ref.intents() != r.intents()) {
                failures.add(where + ": equal-budget check failed: " + r.intents() + " intents, reference "
                        + (ref == null ? "missing" : ref.intents()));
            } else if (!r.withinBudget(BUDGET_TOLERANCE)) {
                failures.add(String.format(Locale.ROOT, "%s: equal-budget check failed: spent %d checks, budget %.1f "
                        + "(%+.2f%%; tolerance ±%.0f%%)", where, r.statusChecks(), r.budgetChecks(),
                        100.0 * (r.statusChecks() - r.budgetChecks()) / r.budgetChecks(), 100 * BUDGET_TOLERANCE));
            }
        }
        return failures;
    }

    static Done runOne(String set, Scenario scenario, Policies.Spec spec, long seed, DetectorSettings detector,
            Budget budget) {
        Policies.RouterSetup setup = Policies.RouterSetup.of(scenario);
        List<Policies.Instruments> routers = new ArrayList<>(1);
        List<CusumDetector.Config> detectors = List.of(detector.detector());
        long micros = budget == null ? -1 : budget.microCreditsPerIntent();
        SimulationResult result = SimulationRunner.run(scenario, seed,
                Policies.factory(spec, setup, detectors, detector.probeShare(), micros, routers::add),
                ObservationListener.NONE);
        AuditReport audit = result.audit();
        if (seed == 1) {
            SimulationResult again = SimulationRunner.run(scenario, seed,
                    Policies.factory(spec, setup, detectors, detector.probeShare(), micros, r -> {}),
                    ObservationListener.NONE);
            audit = audit.withDeterminism(result.resultsSha256(), again.resultsSha256());
        }
        String failure = failure(set + "/" + scenario.name() + " " + spec.name() + " seed " + seed, spec, audit);
        return new Done(RunSummary.of(set, scenario, spec, seed, result, routers.getFirst(),
                budget == null ? Double.NaN : budget.targetChecks()), failure);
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
