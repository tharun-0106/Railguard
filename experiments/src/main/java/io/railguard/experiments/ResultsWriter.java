package io.railguard.experiments;

import io.railguard.sim.scenario.Scenario;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.ToDoubleFunction;

/**
 * Writes an experiment's results: one CSV row per run, a CSV of means with bootstrap CIs, and a
 * generated markdown section in {@code RESULTS.md} between {@code <!-- BEGIN GENERATED <label> -->}
 * and {@code <!-- END GENERATED <label> -->} markers, leaving hand-written sections alone. Output
 * contains no wall-clock times, so the same runs always give the same bytes.
 */
public final class ResultsWriter {

    /** A reported metric: name, how to read it from a run, and how to print it. */
    record Metric(String name, String header, ToDoubleFunction<RunSummary> value, String format) {}

    static final List<Metric> METRICS = List.of(
            new Metric("success_rate", "Success %", r -> 100 * r.successRate(), "%.2f"),
            new Metric("incident_success_rate", "Incident-window success %", r -> 100 * r.incidentSuccessRate(),
                    "%.2f"),
            new Metric("gmv_crore", "GMV (₹ cr)", RunSummary::gmvCrore, "%.2f"),
            new Metric("checks_per_indeterminate", "Checks per indeterminate", RunSummary::checksPerIndeterminate,
                    "%.2f"),
            new Metric("peak_calls_per_second", "Peak calls/s, one bank", r -> r.peakCallsPerSecond(), "%.1f"),
            new Metric("ttr_p50_min", "Resolution p50 (min)", r -> r.ttrP50Ms() / 60_000.0, "%.1f"),
            new Metric("ttr_p90_min", "Resolution p90 (min)", r -> r.ttrP90Ms() / 60_000.0, "%.1f"),
            new Metric("resolved_10min_pct", "Resolved ≤ 10 min %", r -> 100 * r.resolvedWithin10MinShare(), "%.1f"),
            new Metric("npci_violations", "NPCI violations", r -> r.npciViolations(), "%.0f"));

    /** Outage-detection metrics (DESIGN §8.5), from each run's detector; see {@link Detection}. */
    static final List<Metric> DETECTION_METRICS = List.of(
            new Metric("detected_pct", "Detected %", r -> r.detection().detectedPercent(), "%.1f"),
            new Metric("detection_delay_min", "Detection delay (min)", r -> r.detection().delayMinutes(), "%.1f"),
            new Metric("recovery_min", "Recovery (min)", r -> r.detection().recoveryMinutes(), "%.1f"),
            new Metric("false_alarms_per_day", "False alarms / day", r -> r.detection().falseAlarmsPerDay(),
                    "%.2f"));

    private ResultsWriter() {}

    /** One row per run. */
    static String runsCsv(List<RunSummary> runs) {
        StringBuilder b = new StringBuilder("set,scenario,policy,seed,bypasses_limits,intents,successes,"
                + "incident_intents,incident_successes,gmv_paise,status_checks,indeterminate,peak_calls_per_second,"
                + "status_api_refused,ttr_eligible,ttr_p50_ms,ttr_p90_ms,resolved_within_10min,npci_violations,"
                + "other_violations,gate_deferrals,detectable_incidents,detected_incidents,detection_delay_sum_ms,"
                + "recovery_sum_ms,false_alarms,budget_checks,attempts,cascaded_intents,fees_paise,results_sha256\n");
        for (RunSummary r : runs) {
            b.append(String.join(",", r.set(), r.scenario(), r.policy(), Long.toString(r.seed()),
                    Boolean.toString(r.bypassesLimits()), Long.toString(r.intents()), Long.toString(r.successes()),
                    Long.toString(r.incidentIntents()), Long.toString(r.incidentSuccesses()),
                    Long.toString(r.gmvPaise()), Long.toString(r.statusChecks()), Long.toString(r.indeterminate()),
                    Integer.toString(r.peakCallsPerSecond()), Long.toString(r.statusApiRefused()),
                    Long.toString(r.ttrEligible()), Long.toString(r.ttrP50Ms()), Long.toString(r.ttrP90Ms()),
                    Long.toString(r.resolvedWithin10Min()), Long.toString(r.npciViolations()),
                    Long.toString(r.otherViolations()), Long.toString(r.gateDeferrals()),
                    Integer.toString(r.detection().detectable()), Integer.toString(r.detection().detected()),
                    Long.toString(r.detection().delaySumMs()), Long.toString(r.detection().recoverySumMs()),
                    Integer.toString(r.detection().falseAlarms()), num(r.budgetChecks()), Long.toString(r.attempts()),
                    Long.toString(r.cascadedIntents()), Long.toString(r.feesPaise()), r.resultsSha256()))
                    .append('\n');
        }
        return b.toString();
    }

    /** Mean and 95% bootstrap CI per (scenario, policy, metric). */
    static String summaryCsv(List<Scenario> scenarios, List<Policies.Spec> policies, List<RunSummary> runs) {
        StringBuilder b = new StringBuilder("set,scenario,policy,metric,mean,ci_low,ci_high,n\n");
        for (Scenario s : scenarios) {
            for (Policies.Spec p : policies) {
                List<RunSummary> cell = cell(runs, s.name(), p.name());
                for (Metric m : allMetrics()) {
                    Bootstrap.Ci ci = ci(cell, s.name(), p.name(), m);
                    b.append(String.format(Locale.ROOT, "%s,%s,%s,%s,%s,%s,%s,%d%n", cell.getFirst().set(), s.name(),
                            p.name(), m.name(), num(ci.mean()), num(ci.low()), num(ci.high()), ci.n()));
                }
            }
        }
        return b.toString();
    }

    static List<Metric> allMetrics() {
        List<Metric> all = new ArrayList<>(METRICS);
        all.addAll(DETECTION_METRICS);
        return all;
    }

    /** Section heading for a report name, e.g. "Baselines on holdout scenarios". */
    static String title(String report, String set) {
        String what = switch (report) {
            case "baselines" -> "Baselines";
            case "pending-aware" -> "Pending-aware posterior";
            case "detection" -> "Outage detection and elimination";
            case "allocator" -> "VOI status-check allocator";
            case "allocator-limits" -> "VOI allocator: NPCI limits and budget curve";
            case "feedback-cost" -> "Feedback-cost-aware routing and cascade";
            case "ope" -> "Off-policy evaluation with pending outcomes";
            default -> Character.toUpperCase(report.charAt(0)) + report.substring(1).replace('-', ' ');
        };
        return what + " on " + set + " scenarios";
    }

    /** The generated markdown section, markers included. */
    static String markdown(String label, String title, String command, String set, List<Scenario> scenarios,
            List<Policies.Spec> policies, List<RunSummary> runs, int seeds, String chartDir,
            DetectorSettings detector) {
        return markdown(label, title, command, set, scenarios, policies, runs, seeds, chartDir, detector, "");
    }

    /** As above, with {@code extra} (e.g. the off-policy evaluation part) before the per-scenario tables. */
    static String markdown(String label, String title, String command, String set, List<Scenario> scenarios,
            List<Policies.Spec> policies, List<RunSummary> runs, int seeds, String chartDir,
            DetectorSettings detector, String extra) {
        StringBuilder b = new StringBuilder();
        b.append("<!-- BEGIN GENERATED ").append(label).append(" -->\n");
        b.append("## ").append(title).append("\n\n");
        long minIntents = runs.stream().mapToLong(RunSummary::intents).min().orElse(0);
        long maxIntents = runs.stream().mapToLong(RunSummary::intents).max().orElse(0);
        b.append(String.format(Locale.ROOT, "Generated by `%s`. Set **%s**, %d scenarios, seeds 1–%d, %,d–%,d intents "
                + "per run. Each cell is the mean over seeds with a 95%% percentile bootstrap CI over seeds "
                + "(%,d resamples) in brackets. Every run was audited; seed 1 of every (scenario, policy) ran twice "
                + "with identical results hashes (R6).%n%n", command, set, scenarios.size(), seeds, minIntents,
                maxIntents, Bootstrap.RESAMPLES));
        b.append("""
                Policies: routing `static` (cheapest fee always), `wrr` (weighted random split, weights ∝ 1/fee), \
                `swsr` (ε-greedy on 5-min success rate per PSP and method, ε = 0.05), `ts` (Thompson sampling, \
                hierarchical PSP → method → bank, 15-min half-life, γ = 0.02 uniform floor); resolver `schedule` \
                (webhook first, checks at 90 s, ~10 min, ~60 min through the NPCI gate) or `naive` (check every \
                10 s until resolved, **bypasses NPCI limits** — a reference for what limits prevent, not a \
                budget-matched comparison; marked †).""");
        b.append(policies.stream().anyMatch(Policies.Spec::cascade)
                ? " Policies ending in `+cascade` retry a technical decline once, at a PSP not tried yet for the "
                        + "intent, if it arrives within 60 s of the first attempt (DESIGN §8.6); business declines "
                        + "and pending or timed-out attempts never cascade. Every other policy makes one attempt per "
                        + "intent.\n\n"
                : " One attempt per intent: no cascade.\n\n");
        b.append("""
                Metrics: **success** = intents that eventually moved money (ground truth, pending included) / \
                intents. **Incident-window success** = the same over intents that arrived while an incident was \
                active and whose method and payer bank it covers (any PSP). **Checks per indeterminate** = status \
                calls / attempts that answered pending or timed out. **Peak calls/s** = the most status calls one \
                bank received in one second. **Resolution** = time from attempt creation until the router learned \
                the final outcome, for indeterminate attempts created ≥ 2 h before the run stopped; 120 min means \
                "not resolved within 2 h". **NPCI violations** = auditor R4 + R5 counts per run.

                """);
        b.append(String.format(Locale.ROOT, """
                Outage detection (DESIGN §8.5): every run has a CUSUM detector per PSP and per (PSP, payer bank) \
                on the technical-failure signal (technical declines and timeouts count as failures, successes \
                as not, pending attempts when resolved), with the frozen configuration from \
                `config/detector.yaml` (%s; thresholds tuned on train scenarios only). It routes only in `-elim` \
                policies and watches as a shadow everywhere else. **Detected** = detectable incidents (those that \
                change failures) with a target key (the incident's (PSP, bank) paths, and its PSPs when it covers \
                every bank) unhealthy before the incident ends. **Detection delay** = incident start to the first \
                unhealthy target key, over detected incidents. **Recovery** = incident end until every target key \
                is healthy again. **False alarms / day** = keys turning unhealthy outside every incident targeting \
                them (plus 30 min after its end), per simulated day; on `quiet_day` every alarm is false.

                """, detector.describe()));
        if (policies.stream().anyMatch(Policies.Spec::eliminates)) {
            b.append(String.format(Locale.ROOT, """
                    Elimination (`-elim`): a PSP's health for a payment is the worse of its PSP and (PSP, payer bank) \
                    states. The wrapped policy routes among healthy PSPs only; each DEGRADED PSP, and each DOWN PSP \
                    after its cool-down, is probed with probability ρ = %s per attempt; a DOWN PSP in its cool-down \
                    gets nothing; if no PSP is healthy the wrapped policy routes among the rest. Propensities stay \
                    exact.

                    """, DetectorSettings.num(detector.probeShare())));
        }
        if (policies.stream().anyMatch(p -> p.routingFamily().equals(Policies.TS_PENDING_AWARE)
                || p.routingFamily().equals(Policies.TS_LAMBDA))) {
            b.append("""
                    Pending-aware variants (DESIGN §8.2) are `ts` plus pseudo-counts for attempts the router has not                     resolved yet, decayed like `ts`'s own counts from each attempt's start. `ts-pa`: each such attempt                     ≥ 30 s old counts as q(a) of a success and f(a) of a technical failure, from a decayed actuarial                     life table of resolution age per (PSP, payer bank, pending/timeout) pooled toward the PSP and                     global curves (60-min half-life, parents worth 20 pseudo-attempts per age bin), refreshed every                     5 s. `ts-lambda` (ablation): λ = 0.5 failures per attempt unresolved after τ = 90 s, no survival                     model. All parameters were fixed before any run and not tuned.

                    """);
        }

        b.append("### All scenarios pooled\n\n");
        b.append("Per seed, the plain average over scenarios; CI over seeds. Detection is pooled over incidents "
                + "(detected %, delay) and simulated days (false alarms) of all scenarios.\n\n");
        b.append("| Policy | Success % | Incident-window success % | NPCI violations | Detected % | "
                + "Detection delay (min) | False alarms / day |\n| --- | ---: | ---: | ---: | ---: | ---: | ---: |\n");
        for (Policies.Spec p : policies) {
            double[] success = new double[seeds];
            double[] incident = new double[seeds];
            double[] npci = new double[seeds];
            double[] detected = new double[seeds];
            double[] delay = new double[seeds];
            double[] falseAlarms = new double[seeds];
            for (int seed = 1; seed <= seeds; seed++) {
                int k = 0;
                int ki = 0;
                for (Scenario s : scenarios) {
                    for (RunSummary r : cell(runs, s.name(), p.name())) {
                        if (r.seed() == seed) {
                            success[seed - 1] += 100 * r.successRate();
                            npci[seed - 1] += r.npciViolations();
                            k++;
                            if (!Double.isNaN(r.incidentSuccessRate())) {
                                incident[seed - 1] += 100 * r.incidentSuccessRate();
                                ki++;
                            }
                        }
                    }
                }
                success[seed - 1] /= k;
                npci[seed - 1] /= k;
                incident[seed - 1] = ki == 0 ? Double.NaN : incident[seed - 1] / ki;
                pooledDetection(scenarios, runs, p, seed, detected, delay, falseAlarms);
            }
            b.append("| ").append(policyLabel(p)).append(" | ")
                    .append(cellText(Bootstrap.meanCi(success, "pooled|" + p.name() + "|success"), "%.2f"))
                    .append(" | ")
                    .append(cellText(Bootstrap.meanCi(incident, "pooled|" + p.name() + "|incident"), "%.2f"))
                    .append(" | ")
                    .append(cellText(Bootstrap.meanCi(npci, "pooled|" + p.name() + "|npci"), "%.0f"))
                    .append(" | ")
                    .append(cellText(Bootstrap.meanCi(detected, "pooled|" + p.name() + "|detected"), "%.1f"))
                    .append(" | ")
                    .append(cellText(Bootstrap.meanCi(delay, "pooled|" + p.name() + "|delay"), "%.1f"))
                    .append(" | ")
                    .append(cellText(Bootstrap.meanCi(falseAlarms, "pooled|" + p.name() + "|false-alarms"), "%.2f"))
                    .append(" |\n");
        }
        b.append('\n');
        if (AllocatorReport.applies(policies)) {
            b.append(AllocatorReport.markdown(label, set, scenarios, policies, runs, seeds, chartDir));
        }
        if (FeedbackCostReport.applies(policies)) {
            b.append(FeedbackCostReport.markdown(label, scenarios, policies, runs, seeds, chartDir));
        }
        b.append(extra);
        if (policies.size() > Charts.MAX_SERIES) {
            b.append(String.format(Locale.ROOT, "Per-scenario charts below show the first %d policies listed.%n%n",
                    Charts.MAX_SERIES));
        }

        for (Scenario s : scenarios) {
            b.append("### ").append(s.name()).append("\n\n");
            b.append(s.description()).append("\n\n");
            b.append("| Policy |");
            METRICS.forEach(m -> b.append(' ').append(m.header()).append(" |"));
            b.append("\n| --- |");
            METRICS.forEach(m -> b.append(" ---: |"));
            b.append('\n');
            table(b, s, policies, runs, METRICS);
            b.append("| Policy (outage detection) |");
            DETECTION_METRICS.forEach(m -> b.append(' ').append(m.header()).append(" |"));
            b.append("\n| --- |");
            DETECTION_METRICS.forEach(m -> b.append(" ---: |"));
            b.append('\n');
            table(b, s, policies, runs, DETECTION_METRICS);
            b.append("![Success rate over time, ").append(s.name()).append("](").append(chartDir).append('/')
                    .append(Charts.fileName(label, s.name())).append(")\n\n");
        }
        b.append("<!-- END GENERATED ").append(label).append(" -->\n");
        return b.toString();
    }

    private static void table(StringBuilder b, Scenario s, List<Policies.Spec> policies, List<RunSummary> runs,
            List<Metric> metrics) {
        for (Policies.Spec p : policies) {
            List<RunSummary> cell = cell(runs, s.name(), p.name());
            b.append("| ").append(policyLabel(p)).append(" |");
            for (Metric m : metrics) {
                b.append(' ').append(cellText(ci(cell, s.name(), p.name(), m), m.format())).append(" |");
            }
            b.append('\n');
        }
        b.append('\n');
    }

    /** Detection of one policy and seed, pooled over the scenarios' incidents and days. */
    private static void pooledDetection(List<Scenario> scenarios, List<RunSummary> runs, Policies.Spec p, int seed,
            double[] detected, double[] delay, double[] falseAlarms) {
        long detectable = 0;
        long found = 0;
        long delaySum = 0;
        long alarms = 0;
        double days = 0;
        for (Scenario s : scenarios) {
            for (RunSummary r : cell(runs, s.name(), p.name())) {
                if (r.seed() == seed) {
                    Detection d = r.detection();
                    detectable += d.detectable();
                    found += d.detected();
                    delaySum += d.delaySumMs();
                    alarms += d.falseAlarms();
                    days += d.days();
                }
            }
        }
        detected[seed - 1] = detectable == 0 ? Double.NaN : 100.0 * found / detectable;
        delay[seed - 1] = found == 0 ? Double.NaN : delaySum / 60_000.0 / found;
        falseAlarms[seed - 1] = days == 0 ? Double.NaN : alarms / days;
    }

    /**
     * Replaces the marked section of {@code document}, or appends it if the markers are absent. The
     * text outside the markers is kept byte for byte. The line break after the end marker belongs to the
     * section, whether it is {@code \n} or {@code \r\n} (a Windows checkout), so replacing a section
     * twice gives the same document.
     */
    static String replaceSection(String document, String label, String section) {
        String begin = "<!-- BEGIN GENERATED " + label + " -->";
        String end = "<!-- END GENERATED " + label + " -->";
        int from = document.indexOf(begin);
        int to = document.indexOf(end);
        if (from < 0 || to < 0) {
            if (from >= 0 || to >= 0) {
                throw new IllegalArgumentException("only one of the markers for " + label + " is present");
            }
            String sep = document.isEmpty() || document.endsWith("\n\n") ? "" : document.endsWith("\n") ? "\n" : "\n\n";
            return document + sep + section;
        }
        int after = to + end.length();
        if (document.startsWith("\r\n", after)) {
            after += 2;
        } else if (document.startsWith("\n", after)) {
            after++;
        }
        return document.substring(0, from) + section + document.substring(after);
    }

    static void write(Path file, String content) {
        try {
            Files.createDirectories(file.toAbsolutePath().getParent());
            Files.writeString(file, content, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot write " + file, e);
        }
    }

    static String read(Path file) {
        try {
            return Files.exists(file) ? Files.readString(file, StandardCharsets.UTF_8) : "";
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + file, e);
        }
    }

    static List<RunSummary> cell(List<RunSummary> runs, String scenario, String policy) {
        List<RunSummary> out = new ArrayList<>();
        for (RunSummary r : runs) {
            if (r.scenario().equals(scenario) && r.policy().equals(policy)) {
                out.add(r);
            }
        }
        return out;
    }

    static Bootstrap.Ci ci(List<RunSummary> cell, String scenario, String policy, Metric m) {
        double[] values = cell.stream().mapToDouble(m.value()).toArray();
        return Bootstrap.meanCi(values, scenario + "|" + policy + "|" + m.name());
    }

    static String policyLabel(Policies.Spec p) {
        return "`" + p.name() + "`" + (p.bypassesLimits() ? " †" : "");
    }

    static String cellText(Bootstrap.Ci ci, String format) {
        if (Double.isNaN(ci.mean())) {
            return "—";
        }
        String mean = String.format(Locale.ROOT, format, ci.mean());
        if (ci.low() == ci.high()) {
            return mean;
        }
        return mean + " [" + String.format(Locale.ROOT, format, ci.low()) + ", "
                + String.format(Locale.ROOT, format, ci.high()) + "]";
    }

    private static String num(double v) {
        return Double.isNaN(v) ? "" : String.format(Locale.ROOT, "%.6f", v);
    }
}
