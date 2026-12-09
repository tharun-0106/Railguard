package io.railguard.sim.run;

import io.railguard.sim.scenario.Scenario;
import io.railguard.sim.world.CalibrationStats;
import io.railguard.sim.world.CalibrationStats.Kind;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Response-category rates per bank, PSP and method, checked against the calibration targets of
 * DESIGN §6. Computed from the synchronous responses the router would see.
 *
 * <p>Targets (pass/fail bands): technical declines 0.4–1.5% overall, all but at most two banks under
 * 1% and none above 3%; business declines 3–5.5%; pending 1–4%; timeouts at most 0.5%; webhook
 * delivery within 2 percentage points of the scenario's delivery probability.
 */
public record CalibrationReport(
        List<Row> banks, List<Row> psps, List<Row> methods, Row overall, List<Check> checks, List<String> notes) {

    /** Shares of attempts by response category. */
    public record Row(String name, long attempts, double success, double business, double technical, double pending,
            double timeout) {}

    /** One target and whether the run met it. */
    public record Check(String name, String target, String actual, boolean passed) {}

    static final int WEAK_BANKS_ALLOWED = 2;
    static final double BANK_TECH_GOOD = 0.01;
    static final double BANK_TECH_MAX = 0.03;
    static final double TECH_MIN = 0.004;
    static final double TECH_MAX = 0.015;
    static final double BUSINESS_MIN = 0.03;
    static final double BUSINESS_MAX = 0.055;
    static final double PENDING_MIN = 0.01;
    static final double PENDING_MAX = 0.04;
    static final double TIMEOUT_MAX = 0.005;
    static final double WEBHOOK_TOLERANCE = 0.02;

    public CalibrationReport {
        banks = List.copyOf(banks);
        psps = List.copyOf(psps);
        methods = List.copyOf(methods);
        checks = List.copyOf(checks);
        notes = List.copyOf(notes);
    }

    public static CalibrationReport of(Scenario scenario, CalibrationStats stats) {
        List<Row> banks = new ArrayList<>();
        for (int b = 0; b < scenario.banks().size(); b++) {
            int i = b;
            banks.add(row(scenario.banks().get(b).id(), stats.bankTotal(b), k -> stats.bank(i, k)));
        }
        List<Row> psps = new ArrayList<>();
        for (int p = 0; p < scenario.psps().size(); p++) {
            int i = p;
            psps.add(row(scenario.psps().get(p).id(), stats.pspTotal(p), k -> stats.psp(i, k)));
        }
        List<Row> methods = new ArrayList<>();
        for (int m = 0; m < scenario.methods().size(); m++) {
            int i = m;
            methods.add(row(scenario.methods().get(m).method().name(), stats.methodTotal(m), k -> stats.method(i, k)));
        }
        Row overall = row("overall", stats.attempts(), stats::total);

        List<Check> checks = new ArrayList<>();
        checks.add(band("technical decline, overall", overall.technical(), TECH_MIN, TECH_MAX));
        long goodBanks = banks.stream().filter(r -> r.technical() < BANK_TECH_GOOD).count();
        long needGood = Math.max(0, banks.size() - WEAK_BANKS_ALLOWED);
        checks.add(new Check("banks with technical decline < 1%", ">= " + needGood + " of " + banks.size(),
                goodBanks + " of " + banks.size(), goodBanks >= needGood));
        Row worst = banks.stream().max((a, b) -> Double.compare(a.technical(), b.technical())).orElseThrow();
        checks.add(new Check("technical decline, worst bank", "<= " + pct(BANK_TECH_MAX),
                pct(worst.technical()) + " (" + worst.name() + ")", worst.technical() <= BANK_TECH_MAX));
        checks.add(band("business decline, overall", overall.business(), BUSINESS_MIN, BUSINESS_MAX));
        checks.add(band("pending, overall", overall.pending(), PENDING_MIN, PENDING_MAX));
        checks.add(new Check("timeout, overall", "<= " + pct(TIMEOUT_MAX), pct(overall.timeout()),
                overall.timeout() <= TIMEOUT_MAX));
        long indeterminate = stats.webhooksSent() + stats.webhooksLost();
        double delivery = share(stats.webhooksSent(), indeterminate);
        double expected = scenario.webhooks().deliveryProbability();
        checks.add(new Check("webhook delivery", pct(expected) + " +/- " + pct(WEBHOOK_TOLERANCE), pct(delivery),
                indeterminate > 0 && Math.abs(delivery - expected) <= WEBHOOK_TOLERANCE));

        long pending = stats.total(Kind.PENDING);
        long timeouts = stats.total(Kind.TIMEOUT);
        List<String> notes = List.of(
                "attempts in peak windows: " + pct(share(stats.peakAttempts(), stats.attempts())),
                "pending that eventually succeed: " + pct(share(stats.pendingTrueSuccess(), pending)),
                String.format(Locale.ROOT, "pending-to-final delay p50 / p90 / p99: %s / %s / %s",
                        duration(stats.pendingDelayQuantile(0.50)), duration(stats.pendingDelayQuantile(0.90)),
                        duration(stats.pendingDelayQuantile(0.99))),
                "timeouts that actually succeeded: " + pct(share(stats.timeoutTrueSuccess(), timeouts)),
                "webhooks delivered before run end: " + stats.webhooksDelivered() + " of " + stats.webhooksSent()
                        + " sent (" + stats.webhooksLost() + " lost)");
        return new CalibrationReport(banks, psps, methods, overall, checks, notes);
    }

    public boolean passed() {
        return checks.stream().allMatch(Check::passed);
    }

    /** Plain-text report, stable for a given run. */
    public String render() {
        StringBuilder out = new StringBuilder();
        out.append("Calibration (synchronous responses)\n");
        table(out, "bank", banks);
        table(out, "psp", psps);
        table(out, "method", methods);
        table(out, "", List.of(overall));
        out.append('\n');
        for (String note : notes) {
            out.append("  ").append(note).append('\n');
        }
        out.append('\n');
        out.append(String.format(Locale.ROOT, "  %-34s %-18s %-18s %s%n", "check", "target", "actual", ""));
        for (Check c : checks) {
            out.append(String.format(Locale.ROOT, "  %-34s %-18s %-18s %s%n", c.name(), c.target(), c.actual(),
                    c.passed() ? "PASS" : "FAIL"));
        }
        out.append("  calibration: ").append(passed() ? "PASS" : "FAIL").append('\n');
        return out.toString();
    }

    private static void table(StringBuilder out, String header, List<Row> rows) {
        out.append('\n');
        out.append(String.format(Locale.ROOT, "  %-12s %10s %9s %9s %9s %9s %9s%n",
                header, "attempts", "success", "business", "technical", "pending", "timeout"));
        for (Row r : rows) {
            out.append(String.format(Locale.ROOT, "  %-12s %10d %9s %9s %9s %9s %9s%n", r.name(), r.attempts(),
                    pct(r.success()), pct(r.business()), pct(r.technical()), pct(r.pending()), pct(r.timeout())));
        }
    }

    private interface Counter {
        long count(Kind kind);
    }

    private static Row row(String name, long total, Counter counter) {
        return new Row(name, total,
                share(counter.count(Kind.SUCCESS), total),
                share(counter.count(Kind.BUSINESS_DECLINE), total),
                share(counter.count(Kind.TECHNICAL_DECLINE), total),
                share(counter.count(Kind.PENDING), total),
                share(counter.count(Kind.TIMEOUT), total));
    }

    private static Check band(String name, double actual, double min, double max) {
        return new Check(name, pct(min) + " - " + pct(max), pct(actual), actual >= min && actual <= max);
    }

    private static double share(long part, long total) {
        return total == 0 ? 0 : (double) part / total;
    }

    static String pct(double share) {
        return String.format(Locale.ROOT, "%.2f%%", share * 100);
    }

    private static String duration(long millis) {
        if (millis < 60_000) {
            return String.format(Locale.ROOT, "%.0fs", millis / 1000.0);
        }
        if (millis < 3_600_000) {
            return String.format(Locale.ROOT, "%.1fmin", millis / 60_000.0);
        }
        return String.format(Locale.ROOT, "%.2fh", millis / 3_600_000.0);
    }
}
