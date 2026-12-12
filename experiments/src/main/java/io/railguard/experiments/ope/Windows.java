package io.railguard.experiments.ope;

import io.railguard.core.payment.PaymentMethod;
import io.railguard.ope.log.LogRecord;
import io.railguard.sim.metrics.RunMetrics;
import io.railguard.sim.scenario.Incident;
import io.railguard.sim.scenario.Scenario;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * The evaluation windows of a scenario (DESIGN §9): what an analyst evaluates from a log snapshot.
 *
 * <ul>
 *   <li><b>Incident</b>: each incident's own [start, end), over the intents it covers (method and payer
 *       bank), by the minute-cell rule of the incident-window success rate: an intent counts if an
 *       incident is active at the start of its arrival minute.</li>
 *   <li><b>Normal</b>: each whole simulated hour with no incident active and none ended in the 30 min
 *       before it, over every intent.</li>
 * </ul>
 *
 * A window is kept only if its end plus the longest cutoff is within the arrival period, because the
 * router stops observing when the run stops. Windows are in time order (incidents in scenario order,
 * then normal hours).
 */
public final class Windows {

    public static final long MINUTE = 60_000;
    public static final long HOUR = 3_600_000;
    /** Quiet time required after an incident before a normal window, as the detector's false-alarm grace. */
    public static final long GRACE_MILLIS = 30 * MINUTE;

    public enum Kind {
        NORMAL("normal"),
        INCIDENT("incident");

        private final String label;

        Kind(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    /**
     * @param incident the incident for an incident window; null for a normal one
     */
    public record Window(Kind kind, String name, long startMillis, long endMillis, Incident incident) {
        public Window {
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(name, "name");
            if ((kind == Kind.INCIDENT) != (incident != null) || endMillis <= startMillis) {
                throw new IllegalArgumentException("bad window " + name);
            }
        }

        /** Whether an intent arriving at {@code time} with this method and payer bank is in the window. */
        public boolean covers(long scenarioStart, long time, PaymentMethod method, String bank) {
            long minuteStart = scenarioStart + Math.floorDiv(time - scenarioStart, MINUTE) * MINUTE;
            if (minuteStart < startMillis || minuteStart >= endMillis) {
                return false;
            }
            return incident == null || (incident.methods().contains(method) && incident.banks().contains(bank));
        }

        public boolean covers(long scenarioStart, LogRecord r) {
            return covers(scenarioStart, r.decidedAt(), r.context().method(), r.context().bank());
        }

        /**
         * The window's true value in a run: intents that eventually moved money / intents, from the run's
         * ground-truth metrics; NaN if no intent arrived in it.
         */
        public double value(Scenario s, RunMetrics m) {
            long intents = 0;
            long successes = 0;
            for (int minute = 0; minute < m.minutes(); minute++) {
                long t = m.startMillis() + minute * MINUTE;
                if (t < startMillis || t >= endMillis) {
                    continue;
                }
                for (int method = 0; method < m.methods(); method++) {
                    PaymentMethod pm = s.methods().get(method).method();
                    for (int bank = 0; bank < m.banks(); bank++) {
                        if (covers(m.startMillis(), t, pm, s.banks().get(bank).id())) {
                            intents += m.intents(minute, method, bank);
                            successes += m.successes(minute, method, bank);
                        }
                    }
                }
            }
            return intents == 0 ? Double.NaN : (double) successes / intents;
        }
    }

    private Windows() {}

    /** The scenario's windows usable with snapshots up to {@code maxCutoffMillis} after a window ends. */
    public static List<Window> of(Scenario s, long maxCutoffMillis) {
        long start = s.startMillis();
        long last = s.endMillis() - maxCutoffMillis;
        List<Window> out = new ArrayList<>();
        for (Incident i : s.incidents()) {
            if (i.endMillis() <= last && i.startMillis() >= start) {
                out.add(new Window(Kind.INCIDENT, i.name(), i.startMillis(), i.endMillis(), i));
            }
        }
        for (long h = start; h + HOUR <= last; h += HOUR) {
            long from = h;
            long to = h + HOUR;
            boolean quiet = s.incidents().stream()
                    .noneMatch(i -> i.startMillis() < to && i.endMillis() + GRACE_MILLIS > from);
            if (quiet) {
                out.add(new Window(Kind.NORMAL, "hour " + (h - start) / HOUR, from, to, null));
            }
        }
        return List.copyOf(out);
    }
}
