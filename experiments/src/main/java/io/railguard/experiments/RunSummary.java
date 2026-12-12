package io.railguard.experiments;

import io.railguard.core.status.StatusCheckGate;
import io.railguard.sim.audit.AuditReport;
import io.railguard.sim.audit.Invariant;
import io.railguard.sim.metrics.RunMetrics;
import io.railguard.sim.run.SimulationResult;
import io.railguard.sim.scenario.Incident;
import io.railguard.sim.scenario.Scenario;
import java.util.Arrays;

/**
 * The figures of one run (scenario, policy, seed), computed after the run from the simulator's
 * evaluation metrics. Ground truth is used here, for evaluation only.
 *
 * <p>Definitions:
 * <ul>
 *   <li><b>success rate</b>: intents that eventually moved money (any attempt's true outcome) / intents;</li>
 *   <li><b>incident-window success rate</b>: the same over intents that arrived while an incident was
 *       active and whose method and payer bank it covers. The PSP is not a filter: routing around a
 *       failing PSP is what is measured. NaN for a scenario without incidents;</li>
 *   <li><b>time to resolution</b>: from attempt creation until the router learned the final outcome
 *       (webhook or status check), for indeterminate attempts created at least {@link #TTR_HORIZON_MS}
 *       before the run stopped; an attempt still unresolved at the horizon counts as "beyond the horizon",
 *       and a quantile that lands there is reported as the horizon;</li>
 *   <li><b>NPCI violations</b>: auditor R4 + R5 counts (only a limit-bypassing policy may have any);</li>
 *   <li><b>detection</b>: the run's outage detector (the elimination wrapper's, or a shadow one that only
 *       watches) judged against the incidents, see {@link Detection}.</li>
 *   <li><b>budget checks</b>: for a budgeted check allocator, the checks it was meant to spend (its
 *       percent of the reference's spend on the same scenario and seed); NaN otherwise;</li>
 *   <li><b>fees</b>: PSP fees for every attempt started (fees are charged per attempt, so a cascade pays
 *       twice), per intent and per successful intent; <b>attempts per intent</b> and the <b>cascade
 *       share</b> (intents that made a second attempt) show how often cascading happened.</li>
 * </ul>
 */
public record RunSummary(
        String set, String scenario, String policy, long seed, boolean bypassesLimits,
        long intents, long successes, long incidentIntents, long incidentSuccesses, long gmvPaise,
        long statusChecks, long indeterminate, int peakCallsPerSecond, long statusApiRefused,
        long ttrEligible, long ttrP50Ms, long ttrP90Ms, long resolvedWithin10Min,
        long npciViolations, long otherViolations, long gateDeferrals, String resultsSha256,
        long[] bucketIntents, long[] bucketSuccesses, Detection detection, double budgetChecks,
        long attempts, long cascadedIntents, long feesPaise) {

    /** Time-to-resolution horizon: 2 hours (the NPCI per-attempt check window). */
    public static final long TTR_HORIZON_MS = 7_200_000;
    /** Chart bucket length. */
    public static final int BUCKET_MINUTES = 5;

    public double successRate() {
        return (double) successes / intents;
    }

    public double incidentSuccessRate() {
        return incidentIntents == 0 ? Double.NaN : (double) incidentSuccesses / incidentIntents;
    }

    public double gmvCrore() {
        return gmvPaise / 1e9; // 1 crore rupees = 10^7 rupees = 10^9 paise
    }

    public double checksPerIndeterminate() {
        return indeterminate == 0 ? 0 : (double) statusChecks / indeterminate;
    }

    public double resolvedWithin10MinShare() {
        return ttrEligible == 0 ? Double.NaN : (double) resolvedWithin10Min / ttrEligible;
    }

    /** Status checks per 1,000 intents. */
    public double checksPerThousandIntents() {
        return 1_000.0 * statusChecks / intents;
    }

    /** PSP fees per intent, in paise. */
    public double feePerIntentPaise() {
        return (double) feesPaise / intents;
    }

    /** PSP fees per intent that moved money, in paise. */
    public double feePerSuccessPaise() {
        return successes == 0 ? Double.NaN : (double) feesPaise / successes;
    }

    public double attemptsPerIntent() {
        return (double) attempts / intents;
    }

    /** Share of intents that made a second attempt. */
    public double cascadeShare() {
        return (double) cascadedIntents / intents;
    }

    /** Whether the run spent its check budget within {@code tolerance} (a fraction of the budget). */
    public boolean withinBudget(double tolerance) {
        if (Double.isNaN(budgetChecks)) {
            return true;
        }
        return Math.abs(statusChecks - budgetChecks) <= tolerance * budgetChecks;
    }

    /** {@code run}'s first detector is the one reported; {@code budgetChecks} NaN when unbudgeted. */
    public static RunSummary of(String set, Scenario scenario, Policies.Spec spec, long seed, SimulationResult result,
            Policies.Instruments run, double budgetChecks) {
        RunMetrics m = result.metrics();
        boolean[] affected = affectedCells(scenario, m);
        boolean[] targeted = targetedSegments(scenario, m);
        int buckets = (m.minutes() + BUCKET_MINUTES - 1) / BUCKET_MINUTES;
        long[] bucketIntents = new long[buckets];
        long[] bucketSuccesses = new long[buckets];
        long intents = 0;
        long successes = 0;
        long incidentIntents = 0;
        long incidentSuccesses = 0;
        long gmv = 0;
        for (int minute = 0; minute < m.minutes(); minute++) {
            for (int method = 0; method < m.methods(); method++) {
                for (int bank = 0; bank < m.banks(); bank++) {
                    long n = m.intents(minute, method, bank);
                    long s = m.successes(minute, method, bank);
                    intents += n;
                    successes += s;
                    gmv += m.gmvPaise(minute, method, bank);
                    int cell = (minute * m.methods() + method) * m.banks() + bank;
                    if (affected[cell]) {
                        incidentIntents += n;
                        incidentSuccesses += s;
                    }
                    // chart: the incidents' segments (all segments if there are none), whole day
                    if (targeted[method * m.banks() + bank]) {
                        bucketIntents[minute / BUCKET_MINUTES] += n;
                        bucketSuccesses[minute / BUCKET_MINUTES] += s;
                    }
                }
            }
        }

        long eligibleBefore = m.cutoffMillis() - TTR_HORIZON_MS;
        long[] ttr = new long[m.indeterminateAttempts()];
        int eligible = 0;
        long within10 = 0;
        for (int i = 0; i < m.indeterminateAttempts(); i++) {
            if (m.createdAt(i) > eligibleBefore) {
                continue;
            }
            long known = m.knownAt(i);
            long t = known == RunMetrics.UNKNOWN || known - m.createdAt(i) > TTR_HORIZON_MS
                    ? Long.MAX_VALUE
                    : known - m.createdAt(i);
            if (t <= 600_000) {
                within10++;
            }
            ttr[eligible++] = t;
        }
        long[] sorted = Arrays.copyOf(ttr, eligible);
        Arrays.sort(sorted);

        int peak = 0;
        long refused = 0;
        for (int b = 0; b < m.banks(); b++) {
            peak = Math.max(peak, m.peakCallsPerSecond(b));
            refused += m.refused(b);
        }
        AuditReport audit = result.audit();
        long npci = audit.count(Invariant.R4) + audit.count(Invariant.R5);
        long other = 0;
        for (Invariant inv : Invariant.values()) {
            if (inv != Invariant.R4 && inv != Invariant.R5) {
                other += audit.count(inv);
            }
        }
        StatusCheckGate gate = run.router().gate();
        long deferrals = 0;
        for (StatusCheckGate.Rule rule : StatusCheckGate.Rule.values()) {
            deferrals += gate.deferred(rule);
        }
        return new RunSummary(set, scenario.name(), spec.name(), seed, spec.bypassesLimits(), intents, successes,
                incidentIntents, incidentSuccesses, gmv, m.statusChecks(), m.indeterminateAttempts(), peak, refused,
                eligible, quantile(sorted, 0.5), quantile(sorted, 0.9), within10, npci, other, deferrals,
                result.resultsSha256(), bucketIntents, bucketSuccesses,
                Detection.of(scenario, run.health().getFirst(), m.startMillis(), m.cutoffMillis()), budgetChecks,
                m.attempts(), m.cascadedIntents(), m.feesPaise());
    }

    /** The q-quantile (nearest rank) in ms, capped at the horizon; 0 if there are no values. */
    static long quantile(long[] sorted, double q) {
        if (sorted.length == 0) {
            return 0;
        }
        int index = (int) Math.ceil(q * sorted.length) - 1;
        return Math.min(TTR_HORIZON_MS, sorted[Math.max(0, index)]);
    }

    /** Per (minute, method, bank) cell: does an incident active at the minute's start cover this method and bank? */
    static boolean[] affectedCells(Scenario s, RunMetrics m) {
        boolean[] cells = new boolean[m.minutes() * m.methods() * m.banks()];
        for (Incident incident : s.incidents()) {
            for (int minute = 0; minute < m.minutes(); minute++) {
                long t = m.startMillis() + minute * 60_000L;
                if (t < incident.startMillis() || t >= incident.endMillis()) {
                    continue;
                }
                for (int method = 0; method < m.methods(); method++) {
                    if (!incident.methods().contains(s.methods().get(method).method())) {
                        continue;
                    }
                    for (int bank = 0; bank < m.banks(); bank++) {
                        if (incident.banks().contains(s.banks().get(bank).id())) {
                            cells[(minute * m.methods() + method) * m.banks() + bank] = true;
                        }
                    }
                }
            }
        }
        return cells;
    }

    /** Per (method, bank): covered by any incident of the scenario (every segment if it has none). */
    static boolean[] targetedSegments(Scenario s, RunMetrics m) {
        boolean[] seg = new boolean[m.methods() * m.banks()];
        if (s.incidents().isEmpty()) {
            Arrays.fill(seg, true);
            return seg;
        }
        for (Incident incident : s.incidents()) {
            for (int method = 0; method < m.methods(); method++) {
                for (int bank = 0; bank < m.banks(); bank++) {
                    if (incident.methods().contains(s.methods().get(method).method())
                            && incident.banks().contains(s.banks().get(bank).id())) {
                        seg[method * m.banks() + bank] = true;
                    }
                }
            }
        }
        return seg;
    }
}
