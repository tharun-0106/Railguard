package io.railguard.experiments;

import io.railguard.sim.scenario.Scenario;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.ToDoubleFunction;

/**
 * The status-check allocator part of a report (DESIGN §8.4, §13), written when the policies include
 * budgeted check allocators: the equal-budget check, H1 (detection delay), H2 (incident-window
 * success), H3 (limits, peak load and resolution speed on the March 2025 replay), the budget curve and
 * the headline charts. Comparisons are paired by seed against {@link Policies#BUDGET_REFERENCE}: the
 * CI is the bootstrap over seeds of the per-seed difference.
 */
final class AllocatorReport {

    static final String REPLAY = "upi_2025_03_replay";
    static final List<String> HEADLINE_SCENARIOS = List.of("pending_surge", REPLAY);
    static final String HEADLINE_POLICY = "ts-pa+voi";

    private AllocatorReport() {}

    static boolean applies(List<Policies.Spec> policies) {
        return policies.stream().anyMatch(Policies.Spec::budgeted);
    }

    /** Headline and budget-curve charts into {@code chartDir}. */
    static void charts(Path chartDir, String label, String set, List<Scenario> scenarios, List<Policies.Spec> policies,
            List<RunSummary> runs, int seeds) {
        Policies.Spec ref = Policies.parse(Policies.BUDGET_REFERENCE);
        policies.stream().filter(p -> p.name().equals(HEADLINE_POLICY)).findFirst().ifPresent(voi ->
                Charts.headline(chartDir, set, scenarios, HEADLINE_SCENARIOS, ref, voi, runs));
        Map<String, List<Policies.Spec>> curves = curves(policies);
        if (curves.isEmpty()) {
            return;
        }
        List<Charts.CurveSeries> series = new ArrayList<>();
        for (Map.Entry<String, List<Policies.Spec>> e : curves.entrySet()) {
            int n = e.getValue().size();
            double[] x = new double[n];
            double[] mean = new double[n];
            double[] low = new double[n];
            double[] high = new double[n];
            for (int i = 0; i < n; i++) {
                Policies.Spec p = e.getValue().get(i);
                Bootstrap.Ci ci = Bootstrap.meanCi(pooledIncident(scenarios, runs, p.name(), seeds),
                        "pooled|" + p.name() + "|incident");
                x[i] = p.budgetPercent();
                mean[i] = ci.mean();
                low[i] = ci.low();
                high[i] = ci.high();
            }
            series.add(new Charts.CurveSeries(e.getKey(), x, mean, low, high));
        }
        double reference = Bootstrap.mean(finite(pooledIncident(scenarios, runs, Policies.BUDGET_REFERENCE, seeds)));
        Charts.budgetCurve(chartDir.resolve(label + "-budget-curve.png"),
                "Incident-window success vs check budget (" + set + ", all scenarios pooled, " + seeds + " seeds)",
                Policies.BUDGET_REFERENCE, reference, series);
    }

    /** The markdown subsections, placed after the pooled table. */
    static String markdown(String label, String set, List<Scenario> scenarios, List<Policies.Spec> policies,
            List<RunSummary> runs, int seeds, String chartDir) {
        String ref = Policies.BUDGET_REFERENCE;
        List<Policies.Spec> compared = policies.stream().filter(p -> p.budgeted() && p.budgetPercent() == 100).toList();
        StringBuilder b = new StringBuilder();
        b.append(String.format(Locale.ROOT, """
                Check allocators (DESIGN §8.4): `voi` scores each pending payment the gate would let it check now by \
                urgency + P(resolved) × information value (decision relevance and detector suspicion included); \
                `voi-u` (ablation) by urgency alone. Both spend a budget matched to `%s` on the same scenario and \
                seed: x%% of its checks, earned per routed intent (`@x`; no suffix = 100%%). Every check still goes \
                through the NPCI gate. Weights and parameters were fixed before any run. Δ columns are paired by \
                seed against `%s`: mean per-seed difference with a 95%% bootstrap CI over seeds.

                """, ref, ref));

        // equal-budget check
        b.append("### Equal-budget check\n\n");
        b.append(String.format(Locale.ROOT, "Budget = x%% of the checks `%s` sent on the same (scenario, seed); "
                + "tolerance ±%.0f%%. `%s` sent %s checks per run on average.%n%n", ref,
                100 * ExperimentRunner.BUDGET_TOLERANCE, ref,
                String.format(Locale.ROOT, "%,.0f", runs.stream().filter(r -> r.policy().equals(ref))
                        .mapToLong(RunSummary::statusChecks).average().orElse(Double.NaN))));
        b.append("| Policy | Budget | Runs | Mean spend vs budget | Worst gap | Within ±1% |\n"
                + "| --- | ---: | ---: | ---: | ---: | --- |\n");
        for (Policies.Spec p : policies) {
            if (!p.budgeted()) {
                continue;
            }
            List<RunSummary> mine = runs.stream().filter(r -> r.policy().equals(p.name())).toList();
            double sum = 0;
            double worst = 0;
            int bad = 0;
            for (RunSummary r : mine) {
                double gap = r.budgetChecks() == 0 ? (r.statusChecks() == 0 ? 0 : 1)
                        : (r.statusChecks() - r.budgetChecks()) / r.budgetChecks();
                sum += gap;
                worst = Math.max(worst, Math.abs(gap));
                if (!r.withinBudget(ExperimentRunner.BUDGET_TOLERANCE)) {
                    bad++;
                }
            }
            b.append(String.format(Locale.ROOT, "| %s | %d%% | %d | %+.3f%% | %.3f%% | %s |%n",
                    ResultsWriter.policyLabel(p), p.budgetPercent(), mine.size(), 100 * sum / mine.size(), 100 * worst,
                    bad == 0 ? "yes, every run" : "**no: " + bad + " runs**"));
        }
        b.append('\n');

        // H1
        b.append("### H1: detection delay at equal budget\n\n");
        b.append("Minutes from incident start to the first unhealthy target key, with a missed incident counted "
                + "as its full length (the tuning rule, so a policy cannot look faster by missing incidents). "
                + "Lower is better. Scenarios with detectable incidents only.\n\n");
        comparisonHeader(b, compared);
        comparisonRow(b, "All scenarios pooled", "%.2f",
                pooledDelayOrMiss(scenarios, runs, ref, seeds), compared,
                p -> pooledDelayOrMiss(scenarios, runs, p.name(), seeds), "pooled|delay-or-miss");
        for (Scenario s : scenarios) {
            boolean detectable = runs.stream().anyMatch(r -> r.scenario().equals(s.name())
                    && r.detection().detectable() > 0);
            if (detectable) {
                ToDoubleFunction<RunSummary> f = r -> r.detection().delayOrMissMinutes();
                comparisonRow(b, "`" + s.name() + "`", "%.2f", perSeed(runs, s.name(), ref, seeds, f), compared,
                        p -> perSeed(runs, s.name(), p.name(), seeds, f), s.name() + "|delay-or-miss");
            }
        }
        b.append('\n');

        // H2
        b.append("### H2: incident-window success at equal budget\n\n");
        b.append("Share of intents that eventually moved money, over intents that arrived during an incident in "
                + "the segments it covers. Higher is better. Pooled = per-seed average over scenarios with "
                + "incidents.\n\n");
        comparisonHeader(b, compared);
        comparisonRow(b, "All scenarios pooled", "%.2f", pooledIncident(scenarios, runs, ref, seeds), compared,
                p -> pooledIncident(scenarios, runs, p.name(), seeds), "pooled|incident");
        for (Scenario s : scenarios) {
            ToDoubleFunction<RunSummary> f = r -> 100 * r.incidentSuccessRate();
            double[] base = perSeed(runs, s.name(), ref, seeds, f);
            if (finite(base).length > 0) {
                comparisonRow(b, "`" + s.name() + "`", "%.2f", base, compared,
                        p -> perSeed(runs, s.name(), p.name(), seeds, f), s.name() + "|incident");
            }
        }
        b.append('\n');

        // H3
        if (scenarios.stream().anyMatch(s -> s.name().equals(REPLAY))) {
            b.append("### H3: limits, peak load and resolution speed on `").append(REPLAY).append("`\n\n");
            b.append("NPCI violations = auditor R4 + R5 counts per run. Peak calls/s = the most status calls one "
                    + "bank received in one second. Resolution = attempt creation until the router learned the "
                    + "final outcome (120 min = not within 2 h). † bypasses NPCI limits (not budget-matched).\n\n");
            List<ResultsWriter.Metric> h3 = ResultsWriter.METRICS.stream().filter(m -> List.of("npci_violations",
                    "peak_calls_per_second", "checks_per_indeterminate", "ttr_p50_min", "ttr_p90_min",
                    "resolved_10min_pct").contains(m.name())).toList();
            b.append("| Policy |");
            h3.forEach(m -> b.append(' ').append(m.header()).append(" |"));
            b.append(" Δ resolution p90 (min) | Δ resolved ≤ 10 min (pts) |\n| --- |");
            h3.forEach(m -> b.append(" ---: |"));
            b.append(" ---: | ---: |\n");
            for (Policies.Spec p : policies) {
                if (p.budgeted() && p.budgetPercent() != 100) {
                    continue;
                }
                List<RunSummary> cell = ResultsWriter.cell(runs, REPLAY, p.name());
                b.append("| ").append(ResultsWriter.policyLabel(p)).append(" |");
                for (ResultsWriter.Metric m : h3) {
                    b.append(' ').append(ResultsWriter.cellText(ResultsWriter.ci(cell, REPLAY, p.name(), m),
                            m.format())).append(" |");
                }
                List<ToDoubleFunction<RunSummary>> deltas = List.of(r -> r.ttrP90Ms() / 60_000.0,
                        r -> 100 * r.resolvedWithin10MinShare());
                for (int k = 0; k < deltas.size(); k++) {
                    ToDoubleFunction<RunSummary> f = deltas.get(k);
                    String text = p.name().equals(ref) ? "—" : ResultsWriter.cellText(Bootstrap.meanCi(
                            difference(perSeed(runs, REPLAY, p.name(), seeds, f), perSeed(runs, REPLAY, ref, seeds, f)),
                            REPLAY + "|" + p.name() + "|h3-delta-" + k), "%+.2f");
                    b.append(' ').append(text).append(" |");
                }
                b.append('\n');
            }
            b.append('\n');
        }

        // budget curve
        Map<String, List<Policies.Spec>> curves = curves(policies);
        if (!curves.isEmpty()) {
            b.append("### Budget curve\n\n");
            b.append("Pooled over all scenarios. Δ is against `").append(ref)
                    .append("` at its own (100%) budget, paired by seed.\n\n");
            b.append("| Policy | Budget | Incident-window success % | Δ vs `").append(ref)
                    .append("` (pts) | Detection delay (min, misses = length) | Checks per indeterminate |\n"
                            + "| --- | ---: | ---: | ---: | ---: | ---: |\n");
            double[] refIncident = pooledIncident(scenarios, runs, ref, seeds);
            for (List<Policies.Spec> curve : curves.values()) {
                for (Policies.Spec p : curve) {
                    double[] inc = pooledIncident(scenarios, runs, p.name(), seeds);
                    double[] checks = pooled(scenarios, runs, p.name(), seeds, RunSummary::checksPerIndeterminate);
                    b.append("| ").append(ResultsWriter.policyLabel(p)).append(" | ").append(p.budgetPercent())
                            .append("% | ")
                            .append(ResultsWriter.cellText(Bootstrap.meanCi(inc, "pooled|" + p.name() + "|incident"),
                                    "%.2f"))
                            .append(" | ")
                            .append(ResultsWriter.cellText(Bootstrap.meanCi(difference(inc, refIncident),
                                    "pooled|" + p.name() + "|incident-delta"), "%+.2f"))
                            .append(" | ")
                            .append(ResultsWriter.cellText(Bootstrap.meanCi(pooledDelayOrMiss(scenarios, runs,
                                    p.name(), seeds), "pooled|" + p.name() + "|delay-or-miss"), "%.2f"))
                            .append(" | ")
                            .append(ResultsWriter.cellText(Bootstrap.meanCi(checks, "pooled|" + p.name() + "|checks"),
                                    "%.2f"))
                            .append(" |\n");
                }
            }
            b.append("\n![Incident-window success vs check budget](").append(chartDir).append('/').append(label)
                    .append("-budget-curve.png)\n\n");
        }

        // headline charts
        if (policies.stream().anyMatch(p -> p.name().equals(HEADLINE_POLICY))) {
            List<String> present = scenarios.stream().map(Scenario::name).filter(HEADLINE_SCENARIOS::contains).toList();
            if (!present.isEmpty()) {
                b.append("### Headline: `").append(ref).append("` vs `").append(HEADLINE_POLICY).append("`\n\n");
                for (String name : present) {
                    b.append("![Success rate over time, ").append(name).append(", equal check budget](")
                            .append(chartDir).append('/').append(Charts.headlineFileName(set, name)).append(")\n\n");
                }
            }
        }
        return b.toString();
    }

    /** Budgeted (routing, allocator) families run at more than one budget, each ordered by budget. */
    static Map<String, List<Policies.Spec>> curves(List<Policies.Spec> policies) {
        Map<String, List<Policies.Spec>> families = new LinkedHashMap<>();
        for (Policies.Spec p : policies) {
            if (p.budgeted()) {
                String family = p.routing() + "+" + p.baseResolver() + (p.cascade() ? "+" + Policies.CASCADE : "");
                families.computeIfAbsent(family, k -> new ArrayList<>()).add(p);
            }
        }
        Map<String, List<Policies.Spec>> curves = new LinkedHashMap<>();
        families.forEach((name, specs) -> {
            if (specs.size() > 1) {
                List<Policies.Spec> sorted = new ArrayList<>(specs);
                sorted.sort((x, y) -> Integer.compare(x.budgetPercent(), y.budgetPercent()));
                curves.put(name, sorted);
            }
        });
        return curves;
    }

    private static void comparisonHeader(StringBuilder b, List<Policies.Spec> compared) {
        b.append("| Scenario | `").append(Policies.BUDGET_REFERENCE).append("` |");
        for (Policies.Spec p : compared) {
            b.append(" `").append(p.name()).append("` | Δ `").append(p.name()).append("` |");
        }
        b.append("\n| --- | ---: |");
        compared.forEach(p -> b.append(" ---: | ---: |"));
        b.append('\n');
    }

    private static void comparisonRow(StringBuilder b, String row, String format, double[] reference,
            List<Policies.Spec> compared, java.util.function.Function<Policies.Spec, double[]> values, String label) {
        b.append("| ").append(row).append(" | ")
                .append(ResultsWriter.cellText(Bootstrap.meanCi(reference, label + "|" + Policies.BUDGET_REFERENCE),
                        format))
                .append(" |");
        for (Policies.Spec p : compared) {
            double[] v = values.apply(p);
            b.append(' ').append(ResultsWriter.cellText(Bootstrap.meanCi(v, label + "|" + p.name()), format))
                    .append(" | ")
                    .append(ResultsWriter.cellText(Bootstrap.meanCi(difference(v, reference),
                            label + "|" + p.name() + "|delta"), "%+" + format.substring(1)))
                    .append(" |");
        }
        b.append('\n');
    }

    /** Per seed (index seed − 1), the run's value; NaN if the run is missing or undefined. */
    static double[] perSeed(List<RunSummary> runs, String scenario, String policy, int seeds,
            ToDoubleFunction<RunSummary> f) {
        double[] out = new double[seeds];
        java.util.Arrays.fill(out, Double.NaN);
        for (RunSummary r : runs) {
            if (r.scenario().equals(scenario) && r.policy().equals(policy) && r.seed() >= 1 && r.seed() <= seeds) {
                out[(int) r.seed() - 1] = f.applyAsDouble(r);
            }
        }
        return out;
    }

    /** Per seed, the plain average over scenarios where the value is defined. */
    static double[] pooled(List<Scenario> scenarios, List<RunSummary> runs, String policy, int seeds,
            ToDoubleFunction<RunSummary> f) {
        double[] sum = new double[seeds];
        int[] n = new int[seeds];
        for (Scenario s : scenarios) {
            double[] v = perSeed(runs, s.name(), policy, seeds, f);
            for (int i = 0; i < seeds; i++) {
                if (!Double.isNaN(v[i])) {
                    sum[i] += v[i];
                    n[i]++;
                }
            }
        }
        for (int i = 0; i < seeds; i++) {
            sum[i] = n[i] == 0 ? Double.NaN : sum[i] / n[i];
        }
        return sum;
    }

    /** Per seed, incident-window success in % averaged over scenarios with incidents (as the pooled table). */
    static double[] pooledIncident(List<Scenario> scenarios, List<RunSummary> runs, String policy, int seeds) {
        return pooled(scenarios, runs, policy, seeds, r -> 100 * r.incidentSuccessRate());
    }

    /** Per seed, detection delay over every detectable incident of every scenario, misses counted as their length. */
    static double[] pooledDelayOrMiss(List<Scenario> scenarios, List<RunSummary> runs, String policy, int seeds) {
        long[] sum = new long[seeds];
        int[] n = new int[seeds];
        for (RunSummary r : runs) {
            if (r.policy().equals(policy) && r.seed() >= 1 && r.seed() <= seeds
                    && scenarios.stream().anyMatch(s -> s.name().equals(r.scenario()))) {
                sum[(int) r.seed() - 1] += r.detection().delayOrMissMs();
                n[(int) r.seed() - 1] += r.detection().detectable();
            }
        }
        double[] out = new double[seeds];
        for (int i = 0; i < seeds; i++) {
            out[i] = n[i] == 0 ? Double.NaN : sum[i] / 60_000.0 / n[i];
        }
        return out;
    }

    /** Element-wise a − b; NaN where either is NaN. */
    static double[] difference(double[] a, double[] b) {
        double[] d = new double[a.length];
        for (int i = 0; i < a.length; i++) {
            d[i] = a[i] - b[i];
        }
        return d;
    }

    private static double[] finite(double[] x) {
        return java.util.Arrays.stream(x).filter(v -> !Double.isNaN(v)).toArray();
    }
}
