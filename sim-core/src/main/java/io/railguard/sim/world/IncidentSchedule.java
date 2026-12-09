package io.railguard.sim.world;

import io.railguard.sim.scenario.Incident;
import io.railguard.sim.scenario.Incident.EffectKind;
import io.railguard.sim.scenario.Scenario;
import java.util.List;

/**
 * The scenario's incidents, indexed for fast lookup: which effects apply to an attempt on (PSP, bank,
 * method) created at a given time, and how arrivals and status-API capacity change. Incidents combine
 * in file order: adds sum, multipliers multiply, overrides move each in turn. Immutable; draws no
 * randomness, so incidents never shift a random stream.
 */
public final class IncidentSchedule {

    private static final EffectKind[] KINDS = EffectKind.values();

    private final Entry[] entries;
    private final double[] bankPendingSuccess;

    private record Entry(Incident incident, long start, long end, boolean[] psp, boolean[] bank, boolean[] method,
            double[] effect) {

        boolean has(EffectKind kind) {
            return !Double.isNaN(effect[kind.ordinal()]);
        }

        double value(EffectKind kind) {
            return effect[kind.ordinal()];
        }
    }

    private IncidentSchedule(Entry[] entries, double[] bankPendingSuccess) {
        this.entries = entries;
        this.bankPendingSuccess = bankPendingSuccess;
    }

    /** No incidents. */
    public static IncidentSchedule none() {
        return new IncidentSchedule(new Entry[0], new double[0]);
    }

    public static IncidentSchedule of(Scenario scenario) {
        List<String> pspIds = scenario.psps().stream().map(Scenario.PspSpec::id).toList();
        List<String> bankIds = scenario.banks().stream().map(Scenario.BankSpec::id).toList();
        var methods = scenario.methods().stream().map(Scenario.MethodSpec::method).toList();
        Entry[] entries = new Entry[scenario.incidents().size()];
        for (int i = 0; i < entries.length; i++) {
            Incident incident = scenario.incidents().get(i);
            boolean[] psp = new boolean[pspIds.size()];
            incident.psps().forEach(id -> psp[pspIds.indexOf(id)] = true);
            boolean[] bank = new boolean[bankIds.size()];
            incident.banks().forEach(id -> bank[bankIds.indexOf(id)] = true);
            boolean[] method = new boolean[methods.size()];
            incident.methods().forEach(m -> method[methods.indexOf(m)] = true);
            double[] effect = new double[KINDS.length];
            for (EffectKind kind : KINDS) {
                Double v = incident.effects().get(kind);
                effect[kind.ordinal()] = v == null ? Double.NaN : v;
            }
            entries[i] = new Entry(incident, incident.startMillis(), incident.endMillis(), psp, bank, method, effect);
        }
        double[] pendingSuccess = scenario.banks().stream()
                .mapToDouble(Scenario.BankSpec::pendingSuccessProbability).toArray();
        return new IncidentSchedule(entries, pendingSuccess);
    }

    public boolean isEmpty() {
        return entries.length == 0;
    }

    /** Effects for an attempt on (psp, bank, method index) created at {@code time}. */
    public Conditions conditions(int psp, int bank, int method, long time) {
        double pspTech = 0;
        double bankTech = 0;
        double timeout = 0;
        double pending = 0;
        double pendingSuccess = Double.NaN;
        double delay = 1;
        double latency = 1;
        boolean any = false;
        for (Entry e : entries) {
            if (time < e.start || time >= e.end || !e.psp[psp] || !e.bank[bank] || !e.method[method]) {
                continue;
            }
            double s = e.incident.severityAt(time);
            if (s == 0) {
                continue;
            }
            any = true;
            pspTech += add(e, EffectKind.PSP_TECH_DECLINE_ADD, s);
            bankTech += add(e, EffectKind.BANK_TECH_DECLINE_ADD, s);
            timeout += add(e, EffectKind.TIMEOUT_ADD, s);
            pending += add(e, EffectKind.PENDING_ADD, s);
            delay *= multiplier(e, EffectKind.PENDING_DELAY_MULTIPLIER, s);
            latency *= multiplier(e, EffectKind.LATENCY_MULTIPLIER, s);
            if (e.has(EffectKind.PENDING_SUCCESS)) {
                double from = Double.isNaN(pendingSuccess) ? bankPendingSuccess[bank] : pendingSuccess;
                pendingSuccess = from + s * (e.value(EffectKind.PENDING_SUCCESS) - from);
            }
        }
        if (!any) {
            return Conditions.NONE;
        }
        return new Conditions(pspTech, bankTech, timeout, pending, pendingSuccess, delay, latency);
    }

    /** Arrival-rate multiplier at {@code time}. */
    public double arrivalMultiplier(long time) {
        return globalMultiplier(EffectKind.ARRIVAL_MULTIPLIER, -1, time);
    }

    /** Status-API capacity multiplier for {@code bank} at {@code time}. */
    public double statusCapacityMultiplier(int bank, long time) {
        return globalMultiplier(EffectKind.STATUS_API_CAPACITY_MULTIPLIER, bank, time);
    }

    private double globalMultiplier(EffectKind kind, int bank, long time) {
        double m = 1;
        for (Entry e : entries) {
            if (time < e.start || time >= e.end || !e.has(kind) || (bank >= 0 && !e.bank[bank])) {
                continue;
            }
            m *= multiplier(e, kind, e.incident.severityAt(time));
        }
        return m;
    }

    private static double add(Entry e, EffectKind kind, double severity) {
        return e.has(kind) ? severity * e.value(kind) : 0;
    }

    private static double multiplier(Entry e, EffectKind kind, double severity) {
        return e.has(kind) ? 1 + severity * (e.value(kind) - 1) : 1;
    }
}
