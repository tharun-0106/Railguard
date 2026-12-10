package io.railguard.experiments;

import io.railguard.core.health.CusumDetector;
import io.railguard.core.health.HealthTransition;
import io.railguard.sim.audit.AuditReport;
import io.railguard.sim.run.SimulationResult;
import io.railguard.sim.run.SimulationRunner;
import io.railguard.sim.scenario.Scenario;
import io.railguard.sim.world.ObservationListener;
import java.io.PrintStream;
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

/**
 * Outage-detector threshold tuning, on {@code scenarios/train} only (CLAUDE.md rule 8). Every train
 * scenario (the quiet day included) runs with {@code ts+schedule} and the whole grid of detectors
 * attached as shadows: they watch the same observation stream and do not route, so one run per
 * (scenario, seed) scores every configuration.
 *
 * <p><b>Rule</b>, fixed before tuning: among configurations whose mean false alarms per simulated day
 * (all keys, all train runs) is at most {@link #MAX_FALSE_ALARMS_PER_DAY}, take the one with the lowest
 * mean detection delay over detectable incidents, a missed incident counting as its full length; ties
 * go to fewer false alarms, then to grid order. If none is feasible, the fewest false alarms wins.
 * Only δ and h₁ are tuned ({@link CusumDetector.Config#of}).
 */
public final class Tuning {

    static final double[] SHIFTS = {0.02, 0.05, 0.10, 0.20};
    static final double[] ALARM_THRESHOLDS = {2, 3, 4, 6, 8, 12, 16, 24, 32};
    static final double MAX_FALSE_ALARMS_PER_DAY = 1.0;
    static final String POLICY = "ts+schedule";
    static final int DEFAULT_SEEDS = 20;
    static final long DEFAULT_INTENTS = 200_000;

    /** One configuration's per-seed figures, pooled over scenarios, with bootstrap CIs over seeds. */
    record Row(CusumDetector.Config config, Bootstrap.Ci falseAlarmsPerDay, Bootstrap.Ci delayOrMissMinutes,
            Bootstrap.Ci detectedPercent, Bootstrap.Ci delayMinutes, Bootstrap.Ci recoveryMinutes) {

        boolean feasible() {
            return falseAlarmsPerDay.mean() <= MAX_FALSE_ALARMS_PER_DAY;
        }
    }

    /** The grid's rows in grid order, the chosen row's index, and invariant failures (empty when clean). */
    record Result(List<Scenario> scenarios, List<Row> rows, int chosen, int runs, List<String> failures) {
        Row best() {
            return rows.get(chosen);
        }
    }

    private record Task(int scenario, long seed) {}

    private record Done(int scenario, long seed, List<Detection> detections, String failure) {}

    private Tuning() {}

    static List<CusumDetector.Config> grid() {
        List<CusumDetector.Config> grid = new ArrayList<>();
        for (double shift : SHIFTS) {
            for (double h : ALARM_THRESHOLDS) {
                grid.add(CusumDetector.Config.of(shift, h));
            }
        }
        return grid;
    }

    static Result run(Path scenarioDir, int seeds, long intents, int threads, List<CusumDetector.Config> grid,
            PrintStream progress) {
        List<Scenario> scenarios = ExperimentRunner.load(scenarioDir.resolve("train"), intents);
        Policies.Spec spec = Policies.parse(POLICY);
        List<Task> tasks = new ArrayList<>();
        for (int s = 0; s < scenarios.size(); s++) {
            for (long seed = 1; seed <= seeds; seed++) {
                tasks.add(new Task(s, seed));
            }
        }
        AtomicInteger done = new AtomicInteger();
        long started = System.nanoTime(); // wall time for progress output only
        List<Done> results = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            List<Future<Done>> futures = new ArrayList<>();
            for (Task t : tasks) {
                futures.add(pool.submit(() -> {
                    Done d = runOne(scenarios.get(t.scenario()), t.scenario(), spec, t.seed(), grid);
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
        List<String> failures = results.stream().map(Done::failure).filter(Objects::nonNull).toList();
        List<Row> rows = new ArrayList<>();
        for (int c = 0; c < grid.size(); c++) {
            rows.add(row(grid.get(c), c, results, seeds));
        }
        return new Result(scenarios, rows, choose(rows), results.size(), failures);
    }

    private static Done runOne(Scenario scenario, int index, Policies.Spec spec, long seed,
            List<CusumDetector.Config> grid) {
        Policies.RouterSetup setup = Policies.RouterSetup.of(scenario);
        List<Policies.Instruments> built = new ArrayList<>(1);
        SimulationResult result = SimulationRunner.run(scenario, seed,
                Policies.factory(spec, setup, grid, DetectorSettings.PROBE_SHARE, built::add), ObservationListener.NONE);
        AuditReport audit = result.audit();
        if (seed == 1) {
            SimulationResult again = SimulationRunner.run(scenario, seed,
                    Policies.factory(spec, setup, grid, DetectorSettings.PROBE_SHARE, r -> {}),
                    ObservationListener.NONE);
            audit = audit.withDeterminism(result.resultsSha256(), again.resultsSha256());
        }
        String failure = ExperimentRunner.failure("train/" + scenario.name() + " " + spec.name() + " seed " + seed
                + " (tuning)", spec, audit);
        List<Detection> detections = new ArrayList<>(grid.size());
        long start = result.metrics().startMillis();
        long end = result.metrics().cutoffMillis();
        for (List<HealthTransition> log : built.getFirst().health()) {
            detections.add(Detection.of(scenario, log, start, end));
        }
        return new Done(index, seed, detections, failure);
    }

    /** Pools one configuration over scenarios per seed, then bootstraps over seeds. */
    private static Row row(CusumDetector.Config config, int c, List<Done> results, int seeds) {
        double[] falseAlarms = new double[seeds];
        double[] delayOrMiss = new double[seeds];
        double[] detected = new double[seeds];
        double[] delay = new double[seeds];
        double[] recovery = new double[seeds];
        for (int seed = 1; seed <= seeds; seed++) {
            long alarms = 0;
            double days = 0;
            long detectable = 0;
            long found = 0;
            long delaySum = 0;
            long delayOrMissSum = 0;
            long recoverySum = 0;
            for (Done d : results) {
                if (d.seed() != seed) {
                    continue;
                }
                Detection x = d.detections().get(c);
                alarms += x.falseAlarms();
                days += x.days();
                detectable += x.detectable();
                found += x.detected();
                delaySum += x.delaySumMs();
                delayOrMissSum += x.delayOrMissMs();
                recoverySum += x.recoverySumMs();
            }
            falseAlarms[seed - 1] = alarms / days;
            delayOrMiss[seed - 1] = detectable == 0 ? Double.NaN : delayOrMissSum / 60_000.0 / detectable;
            detected[seed - 1] = detectable == 0 ? Double.NaN : 100.0 * found / detectable;
            delay[seed - 1] = found == 0 ? Double.NaN : delaySum / 60_000.0 / found;
            recovery[seed - 1] = found == 0 ? Double.NaN : recoverySum / 60_000.0 / found;
        }
        String label = "tuning|" + config.shift() + "|" + config.alarmThreshold() + "|";
        return new Row(config, Bootstrap.meanCi(falseAlarms, label + "fa"),
                Bootstrap.meanCi(delayOrMiss, label + "delay-or-miss"), Bootstrap.meanCi(detected, label + "detected"),
                Bootstrap.meanCi(delay, label + "delay"), Bootstrap.meanCi(recovery, label + "recovery"));
    }

    /** The rule in the class comment. */
    static int choose(List<Row> rows) {
        int best = -1;
        for (int i = 0; i < rows.size(); i++) {
            Row r = rows.get(i);
            if (!r.feasible()) {
                continue;
            }
            if (best < 0 || better(r, rows.get(best))) {
                best = i;
            }
        }
        if (best >= 0) {
            return best;
        }
        for (int i = 0; i < rows.size(); i++) {
            if (best < 0 || rows.get(i).falseAlarmsPerDay().mean() < rows.get(best).falseAlarmsPerDay().mean()) {
                best = i;
            }
        }
        return best;
    }

    private static boolean better(Row a, Row b) {
        int byDelay = Double.compare(a.delayOrMissMinutes().mean(), b.delayOrMissMinutes().mean());
        if (byDelay != 0) {
            return byDelay < 0;
        }
        return a.falseAlarmsPerDay().mean() < b.falseAlarmsPerDay().mean();
    }

    /** The generated RESULTS.md section of a tuning run, markers included. */
    static String markdown(String label, String command, Result result, int seeds, long intents,
            DetectorSettings frozen) {
        StringBuilder b = new StringBuilder();
        b.append("<!-- BEGIN GENERATED ").append(label).append(" -->\n");
        b.append("## Outage-detector tuning on train scenarios\n\n");
        b.append(String.format(Locale.ROOT, """
                Generated by `%s`. Set **train** only, %d scenarios (the quiet day included), seeds 1–%d, \
                %,d intents per run, routing `%s` with every configuration attached as a shadow detector \
                (same observation stream, no effect on routing), %d runs, all audited clean. Each cell is the \
                mean over seeds with a 95%% percentile bootstrap CI over seeds (%,d resamples).

                Rule, fixed before tuning: among configurations with at most %s false alarms per simulated \
                day (all keys, all runs), the lowest mean detection delay over detectable incidents, a miss \
                counting as the incident's full length; ties to fewer false alarms. Only δ (the failure-rate \
                shift the CUSUM looks for) and h₁ (the DEGRADED threshold) are tuned; h₂ = 2·h₁ and the rest \
                were fixed beforehand. **Chosen and frozen in `config/detector.yaml`: %s.** Holdout runs read \
                that file unchanged.

                """, command, result.scenarios().size(), seeds, intents, POLICY, result.runs(),
                Bootstrap.RESAMPLES, DetectorSettings.num(MAX_FALSE_ALARMS_PER_DAY), frozen.describe()));
        b.append("| δ | h₁ | False alarms / day | Delay, miss = length (min) | Detected % | Delay of detected (min)"
                + " | Recovery (min) | |\n| ---: | ---: | ---: | ---: | ---: | ---: | ---: | :---: |\n");
        for (int i = 0; i < result.rows().size(); i++) {
            Row r = result.rows().get(i);
            b.append("| ").append(DetectorSettings.num(r.config().shift())).append(" | ")
                    .append(DetectorSettings.num(r.config().alarmThreshold())).append(" | ")
                    .append(ResultsWriter.cellText(r.falseAlarmsPerDay(), "%.2f")).append(" | ")
                    .append(ResultsWriter.cellText(r.delayOrMissMinutes(), "%.1f")).append(" | ")
                    .append(ResultsWriter.cellText(r.detectedPercent(), "%.1f")).append(" | ")
                    .append(ResultsWriter.cellText(r.delayMinutes(), "%.1f")).append(" | ")
                    .append(ResultsWriter.cellText(r.recoveryMinutes(), "%.1f")).append(" | ")
                    .append(i == result.chosen() ? "**chosen**" : r.feasible() ? "" : "over FA cap").append(" |\n");
        }
        b.append('\n');
        b.append("<!-- END GENERATED ").append(label).append(" -->\n");
        return b.toString();
    }
}
