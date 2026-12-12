package io.railguard.experiments;

import io.railguard.experiments.ope.OpeRun;
import io.railguard.experiments.ope.Windows;
import io.railguard.ope.estimate.CensoringTreatment;
import io.railguard.ope.estimate.Estimators;
import io.railguard.ope.estimate.OffPolicyEstimator;
import io.railguard.sim.scenario.Scenario;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The off-policy evaluation part of a report (DESIGN §9, §13 item 5, hypothesis H4), written when the
 * experiment ran with {@code --ope-log}. For every target, window type (normal or incident) and log
 * cutoff it compares each estimator's estimate from the logging run's log with the target's true value
 * from its own online run on the same (scenario, seed): bias and RMSE in percentage points with 95%
 * bootstrap CIs over seeds, paired differences in absolute error between the censoring-aware and the
 * naive treatments, the share of rows still pending at each cutoff, and bias-by-cutoff charts.
 */
final class OpeReport {

    static final List<String> FAMILIES = List.of("dm", "ips", "snips", "dr");
    static final String[] HEADLINE_SCENARIOS = {"pending_surge", "upi_2025_03_replay"};

    private OpeReport() {}

    static boolean applies(List<ExperimentRunner.OpeResult> ope) {
        return !ope.isEmpty();
    }

    /** Errors of every estimate against the truth, accumulated per seed. */
    static final class Errors {
        final List<String> targets;
        final List<String> estimators;
        final int seeds;
        // [target][kind][cutoff][estimator][seed]
        final double[][][][][] sum;
        final double[][][][][] sumSq;
        final double[][][][][] sumAbs;
        final int[][][][][] count;
        // [kind][cutoff][seed]
        final double[][][] pendingSum;
        final int[][][] pendingCount;
        // [kind][seed]
        final double[][] rowsSum;
        final int[][] windows;

        Errors(List<String> targets, List<String> estimators, int seeds) {
            this.targets = targets;
            this.estimators = estimators;
            this.seeds = seeds;
            int t = targets.size();
            int k = Windows.Kind.values().length;
            int c = OpeRun.CUTOFFS_MILLIS.size();
            int e = estimators.size();
            sum = new double[t][k][c][e][seeds];
            sumSq = new double[t][k][c][e][seeds];
            sumAbs = new double[t][k][c][e][seeds];
            count = new int[t][k][c][e][seeds];
            pendingSum = new double[k][c][seeds];
            pendingCount = new int[k][c][seeds];
            rowsSum = new double[k][seeds];
            windows = new int[k][seeds];
        }

        /** Per-seed mean error (pts) of one cell; NaN for a seed without windows. */
        double[] bias(int t, int k, int c, int e) {
            return perSeed(sum[t][k][c][e], count[t][k][c][e]);
        }

        double[] meanSquared(int t, int k, int c, int e) {
            return perSeed(sumSq[t][k][c][e], count[t][k][c][e]);
        }

        double[] meanAbsolute(int t, int k, int c, int e) {
            return perSeed(sumAbs[t][k][c][e], count[t][k][c][e]);
        }

        /** Standard deviation of the errors of one cell, pooled over seeds and windows. */
        double sd(int t, int k, int c, int e) {
            double s = 0;
            double sq = 0;
            long n = 0;
            for (int seed = 0; seed < seeds; seed++) {
                s += sum[t][k][c][e][seed];
                sq += sumSq[t][k][c][e][seed];
                n += count[t][k][c][e][seed];
            }
            return n < 2 ? Double.NaN : Math.sqrt(Math.max(0, (sq - s * s / n) / (n - 1)));
        }

        long n(int t, int k, int c, int e) {
            long n = 0;
            for (int seed = 0; seed < seeds; seed++) {
                n += count[t][k][c][e][seed];
            }
            return n;
        }

        private static double[] perSeed(double[] sums, int[] counts) {
            double[] out = new double[sums.length];
            for (int i = 0; i < out.length; i++) {
                out[i] = counts[i] == 0 ? Double.NaN : sums[i] / counts[i];
            }
            return out;
        }
    }

    /**
     * Collects the errors of every logging run against its targets' online runs, over the scenarios
     * named in {@code only} (all when null). Errors are in percentage points; a window without intents,
     * or an undefined estimate, is left out.
     */
    static Errors collect(List<Scenario> scenarios, List<String> targets, String logPolicy,
            List<ExperimentRunner.OpeResult> results, int seeds, String only) {
        List<String> estimators = Estimators.grid().stream().map(OffPolicyEstimator::name).toList();
        Errors err = new Errors(targets, estimators, seeds);
        Map<String, ExperimentRunner.OpeResult> byKey = new HashMap<>(); // lookup only
        for (ExperimentRunner.OpeResult r : results) {
            byKey.put(r.scenario() + "|" + r.policy() + "|" + r.seed(), r);
        }
        for (Scenario s : scenarios) {
            if (only != null && !s.name().equals(only)) {
                continue;
            }
            List<Windows.Window> windows = Windows.of(s, OpeRun.maxCutoffMillis());
            for (int seed = 1; seed <= seeds; seed++) {
                ExperimentRunner.OpeResult log = byKey.get(s.name() + "|" + logPolicy + "|" + seed);
                if (log == null || log.log() == null) {
                    throw new IllegalStateException("no log for " + s.name() + " seed " + seed);
                }
                OpeRun.LogResult est = log.log();
                for (int w = 0; w < windows.size(); w++) {
                    int k = windows.get(w).kind().ordinal();
                    if (est.rows()[w] == 0) {
                        continue;
                    }
                    err.rowsSum[k][seed - 1] += est.rows()[w];
                    err.windows[k][seed - 1]++;
                    for (int c = 0; c < OpeRun.CUTOFFS_MILLIS.size(); c++) {
                        err.pendingSum[k][c][seed - 1] += est.pendingShare()[w][c];
                        err.pendingCount[k][c][seed - 1]++;
                    }
                    for (int t = 0; t < targets.size(); t++) {
                        ExperimentRunner.OpeResult online = t == targets.size() - 1
                                ? log
                                : byKey.get(s.name() + "|" + targets.get(t) + "|" + seed);
                        double truth = online.truth()[w];
                        if (Double.isNaN(truth)) {
                            continue;
                        }
                        for (int c = 0; c < OpeRun.CUTOFFS_MILLIS.size(); c++) {
                            for (int e = 0; e < estimators.size(); e++) {
                                double v = est.values()[w][c][t][e];
                                if (Double.isNaN(v)) {
                                    continue;
                                }
                                double d = 100 * (v - truth);
                                err.sum[t][k][c][e][seed - 1] += d;
                                err.sumSq[t][k][c][e][seed - 1] += d * d;
                                err.sumAbs[t][k][c][e][seed - 1] += Math.abs(d);
                                err.count[t][k][c][e][seed - 1]++;
                            }
                        }
                    }
                }
            }
        }
        return err;
    }

    /** Targets in report order: the listed targets, then the logging policy on-policy (last). */
    static List<String> targets(ExperimentRunner.Ope ope) {
        List<String> out = new ArrayList<>(ope.targets().stream().map(Policies.Spec::name).toList());
        out.add(ope.log().name());
        return out;
    }

    static String targetLabel(List<String> targets, int t) {
        return "`" + targets.get(t) + "`" + (t == targets.size() - 1 ? " (on-policy)" : "");
    }

    static String chartFile(String label, String target, Windows.Kind kind) {
        return label + "-ope-bias-" + target.replace('+', '-') + "-" + kind.label() + ".png";
    }

    static Bootstrap.Ci bias(Errors err, int t, int k, int c, int e, String scope) {
        return Bootstrap.meanCi(err.bias(t, k, c, e), key(err, t, k, c, e, scope, "bias"));
    }

    /** RMSE = √(mean over seeds of each seed's mean squared error); its CI is the root of that mean's CI. */
    static Bootstrap.Ci rmse(Errors err, int t, int k, int c, int e, String scope) {
        Bootstrap.Ci mse = Bootstrap.meanCi(err.meanSquared(t, k, c, e), key(err, t, k, c, e, scope, "mse"));
        return new Bootstrap.Ci(Math.sqrt(mse.mean()), Math.sqrt(mse.low()), Math.sqrt(mse.high()), mse.n());
    }

    private static String key(Errors err, int t, int k, int c, int e, String scope, String what) {
        return "ope|" + scope + "|" + err.targets.get(t) + "|" + Windows.Kind.values()[k].label() + "|"
                + OpeRun.CUTOFFS_MILLIS.get(c) + "|" + err.estimators.get(e) + "|" + what;
    }

    static String cutoffLabel(int c) {
        long ms = OpeRun.CUTOFFS_MILLIS.get(c);
        return ms >= 3_600_000 ? ms / 3_600_000 + " h" : ms / 60_000 + " min";
    }

    static String markdown(String label, List<Scenario> scenarios, ExperimentRunner.Ope ope,
            List<ExperimentRunner.OpeResult> results, int seeds, String chartDir) {
        List<String> targets = targets(ope);
        Errors all = collect(scenarios, targets, ope.log().name(), results, seeds, null);
        StringBuilder b = new StringBuilder();
        b.append("### Off-policy evaluation with pending outcomes (H4)\n\n");
        b.append(String.format(Locale.ROOT, """
                Off-policy evaluation (DESIGN §9): `%s` runs online and logs every decision with its propensity \
                and what the router later learned (PSP response, then webhook or status check, with times). \
                Each target is estimated from that log alone and compared with its own online run on the same \
                (scenario, seed): arrivals are identical, so the window's intents are the same. **Targets**: \
                %s, and `%s` itself on-policy (every weight 1, and its truth is the logging run itself, same \
                intents and outcomes: its errors come from censoring alone; off-policy targets also carry the \
                Bernoulli noise of a separate online run and the importance weights' variance). **Windows**: each incident's [start, end) over the \
                intents it covers, and each whole hour with no incident active nor ended in the previous \
                30 min (*normal*); windows ending later than 1 h before arrivals stop are left out. **Cutoff**: \
                the window is estimated from a log snapshot taken 1 min, 10 min or 1 h after it ends; a row \
                whose outcome was not learned by then is *pending at cutoff*. **Truth**: the target run's \
                eventual success rate (ground truth, pending included) over the same intents.

                Estimators: DM (outcome model per (PSP, method, payer bank) on the window's rows, shrunk to \
                (PSP, method), PSP and the window mean with 10 pseudo-rows), IPS, SNIPS and DR (DM + \
                importance-weighted residuals). Treatments of pending rows: **drop** (naive A: rows and their \
                contexts removed), **as-failure** (naive B: reward 0), **aware** (IPS/SNIPS weight observed rows \
                by 1 / P(observed by the cutoff | PSP, bank, pending/timeout, outcome); DM imputes q(a) for \
                pending rows; DR uses both). The censoring model is the router's resolution life table \
                (DESIGN §8.2 defaults) learned from the log only; observe probabilities are floored at %s. \
                Everything was fixed before any run. **Bias** = mean of (estimate − truth) in percentage \
                points; **RMSE** = √(mean squared error); each pooled over a seed's scenarios and windows of a \
                type, then 95%% bootstrap CI over seeds.

                """, ope.log().name(),
                String.join(", ", ope.targets().stream().map(p -> "`" + p.name() + "`").toList()),
                ope.log().name(), io.railguard.ope.censoring.CensoringModel.MIN_OBSERVE_PROBABILITY));

        b.append("#### Rows pending at the cutoff\n\n");
        b.append("Mean over seeds of the per-seed mean over windows; 95% bootstrap CI over seeds.\n\n");
        b.append("| Window | Windows per seed | Rows per window |");
        for (int c = 0; c < OpeRun.CUTOFFS_MILLIS.size(); c++) {
            b.append(" Pending at ").append(cutoffLabel(c)).append(" % |");
        }
        b.append("\n| --- | ---: | ---: |");
        OpeRun.CUTOFFS_MILLIS.forEach(c -> b.append(" ---: |"));
        b.append('\n');
        for (Windows.Kind kind : Windows.Kind.values()) {
            int k = kind.ordinal();
            double[] windows = new double[seeds];
            double[] rows = new double[seeds];
            for (int s = 0; s < seeds; s++) {
                windows[s] = all.windows[k][s];
                rows[s] = all.windows[k][s] == 0 ? Double.NaN : all.rowsSum[k][s] / all.windows[k][s];
            }
            b.append("| ").append(kind.label()).append(" | ")
                    .append(ResultsWriter.cellText(Bootstrap.meanCi(windows, "ope|windows|" + kind.label()), "%.1f"))
                    .append(" | ")
                    .append(ResultsWriter.cellText(Bootstrap.meanCi(rows, "ope|rows|" + kind.label()), "%.0f"));
            for (int c = 0; c < OpeRun.CUTOFFS_MILLIS.size(); c++) {
                double[] p = new double[seeds];
                for (int s = 0; s < seeds; s++) {
                    p[s] = all.pendingCount[k][c][s] == 0 ? Double.NaN
                            : 100 * all.pendingSum[k][c][s] / all.pendingCount[k][c][s];
                }
                b.append(" | ").append(ResultsWriter.cellText(
                        Bootstrap.meanCi(p, "ope|pending|" + kind.label() + "|" + c), "%.2f"));
            }
            b.append(" |\n");
        }
        b.append('\n');

        for (int t = 0; t < targets.size(); t++) {
            b.append("#### H4: target ").append(targetLabel(targets, t)).append(", all scenarios pooled\n\n");
            errorTable(b, all, t, "Bias (pts)", true, "all");
            errorTable(b, all, t, "RMSE (pts)", false, "all");
            pairedTable(b, all, t, "all");
            for (Windows.Kind kind : Windows.Kind.values()) {
                b.append("![Bias by cutoff, ").append(targets.get(t)).append(", ").append(kind.label())
                        .append(" windows](").append(chartDir).append('/')
                        .append(chartFile(label, targets.get(t), kind)).append(")\n\n");
            }
        }

        for (String name : HEADLINE_SCENARIOS) {
            if (scenarios.stream().noneMatch(s -> s.name().equals(name))) {
                continue;
            }
            Errors one = collect(scenarios, targets, ope.log().name(), results, seeds, name);
            b.append("#### Incident windows on `").append(name).append("`\n\n");
            b.append("Bias (pts) per target and cutoff, incident windows of this scenario only; 95% bootstrap CI "
                    + "over seeds.\n\n");
            b.append("| Target | Estimator |");
            for (int c = 0; c < OpeRun.CUTOFFS_MILLIS.size(); c++) {
                b.append(' ').append(cutoffLabel(c)).append(" |");
            }
            b.append("\n| --- | --- |");
            OpeRun.CUTOFFS_MILLIS.forEach(c -> b.append(" ---: |"));
            b.append('\n');
            int k = Windows.Kind.INCIDENT.ordinal();
            for (int t = 0; t < targets.size(); t++) {
                for (int e = 0; e < one.estimators.size(); e++) {
                    if (one.estimators.get(e).startsWith("dm-")) {
                        continue;
                    }
                    b.append("| ").append(targetLabel(targets, t)).append(" | `").append(one.estimators.get(e))
                            .append("` |");
                    for (int c = 0; c < OpeRun.CUTOFFS_MILLIS.size(); c++) {
                        b.append(' ').append(ResultsWriter.cellText(bias(one, t, k, c, e, name), "%+.2f")).append(" |");
                    }
                    b.append('\n');
                }
            }
            b.append('\n');
        }
        return b.toString();
    }

    private static void errorTable(StringBuilder b, Errors err, int t, String what, boolean bias, String scope) {
        b.append("| Estimator (").append(what).append(") |");
        for (Windows.Kind kind : Windows.Kind.values()) {
            for (int c = 0; c < OpeRun.CUTOFFS_MILLIS.size(); c++) {
                b.append(' ').append(kind.label()).append(", ").append(cutoffLabel(c)).append(" |");
            }
        }
        b.append("\n| --- |");
        for (int i = 0; i < Windows.Kind.values().length * OpeRun.CUTOFFS_MILLIS.size(); i++) {
            b.append(" ---: |");
        }
        b.append('\n');
        for (int e = 0; e < err.estimators.size(); e++) {
            b.append("| `").append(err.estimators.get(e)).append("` |");
            for (Windows.Kind kind : Windows.Kind.values()) {
                for (int c = 0; c < OpeRun.CUTOFFS_MILLIS.size(); c++) {
                    Bootstrap.Ci ci = bias ? bias(err, t, kind.ordinal(), c, e, scope)
                            : rmse(err, t, kind.ordinal(), c, e, scope);
                    b.append(' ').append(ResultsWriter.cellText(ci, bias ? "%+.2f" : "%.2f")).append(" |");
                }
            }
            b.append('\n');
        }
        b.append('\n');
    }

    /** Paired per-seed difference in mean absolute error: aware minus each naive treatment (negative = aware better). */
    private static void pairedTable(StringBuilder b, Errors err, int t, String scope) {
        b.append("Paired difference in mean absolute error, censoring-aware minus naive, per seed (pts; negative "
                + "means the censoring-aware estimator is closer to the truth); 95% bootstrap CI over seeds.\n\n");
        b.append("| Estimator | vs |");
        for (Windows.Kind kind : Windows.Kind.values()) {
            for (int c = 0; c < OpeRun.CUTOFFS_MILLIS.size(); c++) {
                b.append(' ').append(kind.label()).append(", ").append(cutoffLabel(c)).append(" |");
            }
        }
        b.append("\n| --- | --- |");
        for (int i = 0; i < Windows.Kind.values().length * OpeRun.CUTOFFS_MILLIS.size(); i++) {
            b.append(" ---: |");
        }
        b.append('\n');
        for (String family : FAMILIES) {
            int aware = err.estimators.indexOf(family + "-" + CensoringTreatment.AWARE.label());
            for (CensoringTreatment naive : List.of(CensoringTreatment.DROP, CensoringTreatment.AS_FAILURE)) {
                int other = err.estimators.indexOf(family + "-" + naive.label());
                b.append("| `").append(family).append("-aware` | ").append(naive.label()).append(" |");
                for (Windows.Kind kind : Windows.Kind.values()) {
                    for (int c = 0; c < OpeRun.CUTOFFS_MILLIS.size(); c++) {
                        double[] a = err.meanAbsolute(t, kind.ordinal(), c, aware);
                        double[] o = err.meanAbsolute(t, kind.ordinal(), c, other);
                        double[] d = new double[a.length];
                        for (int s = 0; s < d.length; s++) {
                            d[s] = a[s] - o[s];
                        }
                        b.append(' ').append(ResultsWriter.cellText(Bootstrap.meanCi(d, "ope|" + scope + "|"
                                + err.targets.get(t) + "|" + kind.label() + "|" + c + "|" + family + "|"
                                + naive.label() + "|dmae"), "%+.2f")).append(" |");
                    }
                }
                b.append('\n');
            }
        }
        b.append('\n');
    }

    /** One bias-by-cutoff chart per (target, window type): DR × 3 treatments, SNIPS aware and drop. */
    static void charts(Path chartDir, String label, String set, List<Scenario> scenarios, ExperimentRunner.Ope ope,
            List<ExperimentRunner.OpeResult> results, int seeds) {
        List<String> targets = targets(ope);
        Errors all = collect(scenarios, targets, ope.log().name(), results, seeds, null);
        double[] minutes = OpeRun.CUTOFFS_MILLIS.stream().mapToDouble(ms -> ms / 60_000.0).toArray();
        List<String> lines = List.of("dr-aware", "dr-drop", "snips-aware", "dr-as-failure", "snips-drop");
        for (int t = 0; t < targets.size(); t++) {
            for (Windows.Kind kind : Windows.Kind.values()) {
                List<Charts.BiasSeries> series = new ArrayList<>();
                for (String name : lines) {
                    int e = all.estimators.indexOf(name);
                    int n = minutes.length;
                    double[] mean = new double[n];
                    double[] lo = new double[n];
                    double[] hi = new double[n];
                    for (int c = 0; c < n; c++) {
                        Bootstrap.Ci ci = bias(all, t, kind.ordinal(), c, e, "all");
                        mean[c] = ci.mean();
                        lo[c] = ci.low();
                        hi[c] = ci.high();
                    }
                    series.add(new Charts.BiasSeries(name, mean, lo, hi, name.startsWith("snips")));
                }
                Charts.biasByCutoff(chartDir.resolve(chartFile(label, targets.get(t), kind)),
                        String.format(Locale.ROOT, "OPE bias by log cutoff: target %s%s, %s windows (%s, %d seeds)",
                                targets.get(t), t == targets.size() - 1 ? " (on-policy)" : "", kind.label(), set,
                                seeds),
                        minutes, series);
            }
        }
    }

    /** One row per (target, window type, cutoff, estimator): bias, RMSE (with CIs), SD of the errors, count. */
    static String csv(List<Scenario> scenarios, ExperimentRunner.Ope ope, List<ExperimentRunner.OpeResult> results,
            int seeds) {
        List<String> targets = targets(ope);
        Errors all = collect(scenarios, targets, ope.log().name(), results, seeds, null);
        StringBuilder b = new StringBuilder("target,on_policy,window,cutoff_ms,estimator,bias_pts,bias_low,bias_high,"
                + "rmse_pts,rmse_low,rmse_high,sd_pts,errors\n");
        for (int t = 0; t < targets.size(); t++) {
            for (Windows.Kind kind : Windows.Kind.values()) {
                for (int c = 0; c < OpeRun.CUTOFFS_MILLIS.size(); c++) {
                    for (int e = 0; e < all.estimators.size(); e++) {
                        Bootstrap.Ci bi = bias(all, t, kind.ordinal(), c, e, "all");
                        Bootstrap.Ci rm = rmse(all, t, kind.ordinal(), c, e, "all");
                        b.append(String.join(",", targets.get(t), Boolean.toString(t == targets.size() - 1),
                                kind.label(), Long.toString(OpeRun.CUTOFFS_MILLIS.get(c)), all.estimators.get(e),
                                num(bi.mean()), num(bi.low()), num(bi.high()), num(rm.mean()), num(rm.low()),
                                num(rm.high()), num(all.sd(t, kind.ordinal(), c, e)),
                                Long.toString(all.n(t, kind.ordinal(), c, e)))).append('\n');
                    }
                }
            }
        }
        return b.toString();
    }

    private static String num(double v) {
        return Double.isNaN(v) ? "" : String.format(Locale.ROOT, "%.6f", v);
    }
}
