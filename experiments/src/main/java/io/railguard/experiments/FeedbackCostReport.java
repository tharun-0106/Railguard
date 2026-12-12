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
 * The feedback-cost and cascade part of a report (DESIGN §8.3, §8.6, §13), written when the policies
 * include a {@code -k<κ>} routing variant or a {@code +cascade} policy: success against status checks
 * and PSP fees for every policy, pooled over scenarios and on the headline scenarios, paired
 * differences against the reference policy, and two trade-off charts. The reference is the first
 * policy listed with neither a κ term nor cascading. No κ is chosen from these results.
 */
final class FeedbackCostReport {

    /** A trade-off metric: header, value per run, format. */
    record Column(String header, ToDoubleFunction<RunSummary> value, String format) {}

    static final List<Column> COLUMNS = List.of(
            new Column("Success %", r -> 100 * r.successRate(), "%.2f"),
            new Column("Incident-window success %", r -> 100 * r.incidentSuccessRate(), "%.2f"),
            new Column("Checks / 1,000 intents", RunSummary::checksPerThousandIntents, "%.1f"),
            new Column("Fee / intent (paise)", RunSummary::feePerIntentPaise, "%.2f"),
            new Column("Fee / successful intent (paise)", RunSummary::feePerSuccessPaise, "%.2f"),
            new Column("Cascaded intents %", r -> 100 * r.cascadeShare(), "%.2f"));

    private FeedbackCostReport() {}

    static boolean applies(List<Policies.Spec> policies) {
        return policies.stream().anyMatch(p -> p.feedbackCost() || p.cascade());
    }

    /** The policy every difference is paired against. */
    static Policies.Spec reference(List<Policies.Spec> policies) {
        return policies.stream().filter(p -> !p.feedbackCost() && !p.cascade()).findFirst()
                .orElse(policies.getFirst());
    }

    static String chartFile(String label, String what) {
        return label + "-tradeoff-" + what + ".png";
    }

    /** Success against checks and against fees, one line per (routing family, resolver, cascade) over κ. */
    static void charts(Path chartDir, String label, String set, List<Scenario> scenarios, List<Policies.Spec> policies,
            List<RunSummary> runs, int seeds) {
        Map<String, List<Policies.Spec>> lines = lines(policies);
        List<Charts.TradeoffSeries> checks = new ArrayList<>();
        List<Charts.TradeoffSeries> fees = new ArrayList<>();
        for (Map.Entry<String, List<Policies.Spec>> e : lines.entrySet()) {
            int n = e.getValue().size();
            double[] xChecks = new double[n];
            double[] xFees = new double[n];
            double[] y = new double[n];
            double[] err = new double[n];
            String[] labels = new String[n];
            for (int i = 0; i < n; i++) {
                Policies.Spec p = e.getValue().get(i);
                Bootstrap.Ci success = pooledCi(scenarios, runs, p, seeds, COLUMNS.getFirst());
                xChecks[i] = Bootstrap.meanCi(pooled(scenarios, runs, p, seeds, COLUMNS.get(2)), "x").mean();
                xFees[i] = Bootstrap.meanCi(pooled(scenarios, runs, p, seeds, COLUMNS.get(3)), "x").mean();
                y[i] = success.mean();
                err[i] = Math.max(success.mean() - success.low(), success.high() - success.mean());
                labels[i] = "κ=" + DetectorSettings.num(p.kappa());
            }
            checks.add(new Charts.TradeoffSeries(e.getKey(), xChecks, y, err, labels));
            fees.add(new Charts.TradeoffSeries(e.getKey(), xFees, y, err, labels));
        }
        String pooled = " (" + set + ", all scenarios pooled, " + seeds + " seeds)";
        Charts.tradeoff(chartDir.resolve(chartFile(label, "checks")), "Success vs status checks over κ" + pooled,
                "Status checks per 1,000 intents", checks);
        Charts.tradeoff(chartDir.resolve(chartFile(label, "fees")), "Success vs PSP fees over κ" + pooled,
                "PSP fees per intent, paise", fees);
    }

    /** The markdown subsections, placed after the pooled table. */
    static String markdown(String label, List<Scenario> scenarios, List<Policies.Spec> policies, List<RunSummary> runs,
            int seeds, String chartDir) {
        Policies.Spec ref = reference(policies);
        StringBuilder b = new StringBuilder();
        b.append("""
                Feedback-cost-aware routing (DESIGN §8.3): `-k<κ>` scores PSP p as θ̃ₚ − κ · ĉₚ, where ĉₚ is the \
                estimated status checks per payment on p for the payment's bank: ĉ(p, b) = r̂(p, b) · k̂(p). r̂ is \
                the decayed share of p's responses that were pending or timed out (15-min half-life; PSP-level prior \
                2% worth 50 responses, bank level pooled toward it with weight 10) and k̂ the decayed status checks \
                sent per indeterminate attempt of p (60-min half-life, prior 1 check worth 20 attempts). The same \
                penalty applies to the Monte Carlo propensity draws, so logged propensities stay exact. A κ variant \
                draws the same random numbers as its family, so `-k0` decides exactly like it. κ values and \
                estimator parameters were fixed before any run; no κ is selected from these results. Fees are the \
                scenario's per-attempt PSP fees, so a cascade pays twice. Checks are spent by the resolver, so with \
                the `schedule` resolver the check count is an outcome of routing, not a fixed budget.

                """);

        b.append("### Trade-off: success vs status checks vs fees\n\n");
        b.append("All scenarios pooled: per seed, the plain average over scenarios (incident-window success over "
                + "scenarios with incidents); 95% bootstrap CI over seeds.\n\n");
        tradeoffTable(b, policies, p -> pooledRow(scenarios, runs, p, seeds));

        b.append("### Paired differences vs `").append(ref.name()).append("`\n\n");
        b.append("Mean per-seed difference, all scenarios pooled, with a 95% bootstrap CI over seeds. Positive "
                + "success is better; negative checks and fees are cheaper.\n\n");
        b.append("| Policy | Δ success (pts) | Δ incident-window success (pts) | Δ checks / 1,000 intents | "
                + "Δ fee / intent (paise) |\n| --- | ---: | ---: | ---: | ---: |\n");
        int[] deltaColumns = {0, 1, 2, 3};
        for (Policies.Spec p : policies) {
            if (p.name().equals(ref.name())) {
                continue;
            }
            b.append("| ").append(ResultsWriter.policyLabel(p)).append(" |");
            for (int c : deltaColumns) {
                Column col = COLUMNS.get(c);
                double[] d = AllocatorReport.difference(pooled(scenarios, runs, p, seeds, col),
                        pooled(scenarios, runs, ref, seeds, col));
                b.append(' ').append(ResultsWriter.cellText(Bootstrap.meanCi(d,
                        "pooled|" + p.name() + "|delta-" + c), col.format().replace("%", "%+"))).append(" |");
            }
            b.append('\n');
        }
        b.append('\n');

        for (String name : AllocatorReport.HEADLINE_SCENARIOS) {
            if (scenarios.stream().noneMatch(s -> s.name().equals(name))) {
                continue;
            }
            b.append("### Trade-off on `").append(name).append("`\n\n");
            b.append("Per-run values; CI over seeds. Δ incident-window success is paired by seed against `")
                    .append(ref.name()).append("`.\n\n");
            tradeoffTable(b, policies, p -> {
                List<RunSummary> cell = ResultsWriter.cell(runs, name, p.name());
                List<String> cells = new ArrayList<>();
                for (int c = 0; c < COLUMNS.size(); c++) {
                    Column col = COLUMNS.get(c);
                    cells.add(ResultsWriter.cellText(Bootstrap.meanCi(cell.stream().mapToDouble(col.value()).toArray(),
                            name + "|" + p.name() + "|tradeoff-" + c), col.format()));
                }
                ToDoubleFunction<RunSummary> inc = COLUMNS.get(1).value();
                cells.add(p.name().equals(ref.name()) ? "—" : ResultsWriter.cellText(Bootstrap.meanCi(
                        AllocatorReport.difference(AllocatorReport.perSeed(runs, name, p.name(), seeds, inc),
                                AllocatorReport.perSeed(runs, name, ref.name(), seeds, inc)),
                        name + "|" + p.name() + "|incident-delta"), "%+.2f"));
                return cells;
            }, "Δ incident-window success (pts)");
        }

        b.append("![Success vs status checks over κ](").append(chartDir).append('/').append(chartFile(label, "checks"))
                .append(")\n\n");
        b.append("![Success vs PSP fees over κ](").append(chartDir).append('/').append(chartFile(label, "fees"))
                .append(")\n\n");
        return b.toString();
    }

    private interface Row {
        List<String> cells(Policies.Spec p);
    }

    private static void tradeoffTable(StringBuilder b, List<Policies.Spec> policies, Row row, String... extra) {
        b.append("| Policy | κ | Cascade |");
        COLUMNS.forEach(c -> b.append(' ').append(c.header()).append(" |"));
        for (String e : extra) {
            b.append(' ').append(e).append(" |");
        }
        b.append("\n| --- | ---: | --- |");
        for (int i = 0; i < COLUMNS.size() + extra.length; i++) {
            b.append(" ---: |");
        }
        b.append('\n');
        for (Policies.Spec p : policies) {
            b.append("| ").append(ResultsWriter.policyLabel(p)).append(" | ")
                    .append(p.feedbackCost() ? DetectorSettings.num(p.kappa()) : "—").append(" | ")
                    .append(p.cascade() ? "yes" : "no").append(" |");
            for (String cell : row.cells(p)) {
                b.append(' ').append(cell).append(" |");
            }
            b.append('\n');
        }
        b.append('\n');
    }

    private static List<String> pooledRow(List<Scenario> scenarios, List<RunSummary> runs, Policies.Spec p,
            int seeds) {
        List<String> cells = new ArrayList<>();
        for (Column c : COLUMNS) {
            cells.add(ResultsWriter.cellText(pooledCi(scenarios, runs, p, seeds, c), c.format()));
        }
        return cells;
    }

    private static Bootstrap.Ci pooledCi(List<Scenario> scenarios, List<RunSummary> runs, Policies.Spec p, int seeds,
            Column c) {
        return Bootstrap.meanCi(pooled(scenarios, runs, p, seeds, c), "pooled|" + p.name() + "|" + c.header());
    }

    private static double[] pooled(List<Scenario> scenarios, List<RunSummary> runs, Policies.Spec p, int seeds,
            Column c) {
        return AllocatorReport.pooled(scenarios, runs, p.name(), seeds, c.value());
    }

    /** Policies grouped by everything but κ, each group ordered by κ (no κ term first). */
    static Map<String, List<Policies.Spec>> lines(List<Policies.Spec> policies) {
        Map<String, List<Policies.Spec>> lines = new LinkedHashMap<>();
        for (Policies.Spec p : policies) {
            String key = p.routingFamily() + (p.eliminates() ? "-elim" : "") + "+" + p.resolver()
                    + (p.cascade() ? "+" + Policies.CASCADE : "");
            lines.computeIfAbsent(key, k -> new ArrayList<>()).add(p);
        }
        lines.values().forEach(l -> l.sort((x, y) -> Double.compare(x.kappa(), y.kappa())));
        return lines;
    }
}
