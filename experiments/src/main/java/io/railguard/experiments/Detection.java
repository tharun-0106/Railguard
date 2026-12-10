package io.railguard.experiments;

import io.railguard.core.health.HealthState;
import io.railguard.core.health.HealthTransition;
import io.railguard.sim.scenario.Incident;
import io.railguard.sim.scenario.Scenario;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Outage-detection figures of one run, from a detector's transitions judged against the scenario's
 * incidents. Ground truth (the incidents) is used here, for evaluation only.
 *
 * <p>Definitions:
 * <ul>
 *   <li>An incident is <b>detectable</b> if it changes failures: a PSP or bank technical-decline add, a
 *       timeout add, a pending add or a pending-success override. Latency, status-API capacity and
 *       arrival effects alone are not outages.</li>
 *   <li>Its <b>target keys</b>: each (PSP, bank) with the PSP and the bank in the incident, and each PSP
 *       of the incident if it covers every bank. A PSP-level alarm during a one-bank incident is not
 *       a detection of it.</li>
 *   <li><b>Detection delay</b>: from incident start to the first moment in the window a target key is
 *       unhealthy (0 if one already is at the start). <b>Missed</b> if none is before the end.</li>
 *   <li><b>Recovery time</b> of a detected incident: from its end until every target key is healthy
 *       again (0 if they already are), censored at the end of the run.</li>
 *   <li><b>False alarm</b>: a key going from healthy to unhealthy outside every detectable incident that
 *       targets it, from start to end + {@link #GRACE_MS} (late-resolving attempts still report the
 *       incident after it ends). Reported per simulated day.</li>
 * </ul>
 *
 * @param detectable    detectable incidents
 * @param detected      of those, detected
 * @param delaySumMs    sum of detection delays of the detected incidents
 * @param delayOrMissMs sum over detectable incidents of the delay, a miss counting as the incident's length
 * @param recoverySumMs sum of recovery times of the detected incidents
 * @param falseAlarms   false alarms
 * @param days          simulated days of the run
 */
public record Detection(int detectable, int detected, long delaySumMs, long delayOrMissMs, long recoverySumMs,
        int falseAlarms, double days) {

    /** After an incident ends, alarms on its targets still count as caused by it for this long. */
    public static final long GRACE_MS = 30 * 60_000L;

    static final Set<Incident.EffectKind> FAILURE_EFFECTS = EnumSet.of(Incident.EffectKind.PSP_TECH_DECLINE_ADD,
            Incident.EffectKind.BANK_TECH_DECLINE_ADD, Incident.EffectKind.TIMEOUT_ADD,
            Incident.EffectKind.PENDING_ADD, Incident.EffectKind.PENDING_SUCCESS);

    public double detectedPercent() {
        return detectable == 0 ? Double.NaN : 100.0 * detected / detectable;
    }

    /** Mean detection delay of detected incidents, in minutes. */
    public double delayMinutes() {
        return detected == 0 ? Double.NaN : delaySumMs / 60_000.0 / detected;
    }

    /** Mean delay over detectable incidents with a miss counted as the incident's length, in minutes. */
    public double delayOrMissMinutes() {
        return detectable == 0 ? Double.NaN : delayOrMissMs / 60_000.0 / detectable;
    }

    public double recoveryMinutes() {
        return detected == 0 ? Double.NaN : recoverySumMs / 60_000.0 / detected;
    }

    public double falseAlarmsPerDay() {
        return falseAlarms / days;
    }

    static boolean detectable(Incident incident) {
        for (Incident.EffectKind k : incident.effects().keySet()) {
            if (FAILURE_EFFECTS.contains(k)) {
                return true;
            }
        }
        return false;
    }

    /** Whether the key (PSP, or PSP and bank when {@code bank} is not null) is a target of the incident. */
    static boolean targets(Scenario s, Incident incident, String psp, String bank) {
        if (!incident.psps().contains(psp)) {
            return false;
        }
        return bank == null ? incident.banks().size() == s.banks().size() : incident.banks().contains(bank);
    }

    /**
     * Evaluates {@code transitions} (time order) for a run of {@code scenario} that ran from
     * {@code startMillis} to {@code endMillis}.
     */
    public static Detection of(Scenario scenario, List<HealthTransition> transitions, long startMillis,
            long endMillis) {
        List<Incident> incidents = scenario.incidents().stream().filter(Detection::detectable).toList();
        int detected = 0;
        long delaySum = 0;
        long delayOrMiss = 0;
        long recoverySum = 0;
        for (Incident incident : incidents) {
            long start = incident.startMillis();
            long end = incident.endMillis();
            int unhealthy = 0; // target keys currently unhealthy
            int i = 0;
            long detectedAt = -1;
            for (; i < transitions.size() && transitions.get(i).timeMillis() < start; i++) {
                unhealthy += apply(scenario, incident, transitions.get(i));
            }
            if (unhealthy > 0) {
                detectedAt = start;
            }
            for (; i < transitions.size() && transitions.get(i).timeMillis() < end; i++) {
                HealthTransition t = transitions.get(i);
                unhealthy += apply(scenario, incident, t);
                if (detectedAt < 0 && unhealthy > 0) {
                    detectedAt = t.timeMillis();
                }
            }
            if (detectedAt < 0) {
                delayOrMiss += end - start;
                continue;
            }
            detected++;
            delaySum += detectedAt - start;
            delayOrMiss += detectedAt - start;
            long recoveredAt = unhealthy == 0 ? end : -1;
            for (; recoveredAt < 0 && i < transitions.size(); i++) {
                HealthTransition t = transitions.get(i);
                unhealthy += apply(scenario, incident, t);
                if (unhealthy == 0) {
                    recoveredAt = t.timeMillis();
                }
            }
            recoverySum += (recoveredAt < 0 ? Math.max(end, endMillis) : recoveredAt) - end;
        }

        int falseAlarms = 0;
        for (HealthTransition t : transitions) {
            if (!t.isAlarm()) {
                continue;
            }
            boolean explained = false;
            for (Incident incident : incidents) {
                if (t.timeMillis() >= incident.startMillis() && t.timeMillis() < incident.endMillis() + GRACE_MS
                        && targets(scenario, incident, t.psp(), t.bank())) {
                    explained = true;
                    break;
                }
            }
            if (!explained) {
                falseAlarms++;
            }
        }
        return new Detection(incidents.size(), detected, delaySum, delayOrMiss, recoverySum, falseAlarms,
                (endMillis - startMillis) / 86_400_000.0);
    }

    /** Applies a transition; returns the change in the number of unhealthy target keys. */
    private static int apply(Scenario s, Incident incident, HealthTransition t) {
        if (!targets(s, incident, t.psp(), t.bank())) {
            return 0;
        }
        boolean was = t.from() != HealthState.HEALTHY;
        boolean is = t.to() != HealthState.HEALTHY;
        return was == is ? 0 : is ? 1 : -1;
    }
}
