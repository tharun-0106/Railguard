package io.railguard.sim.truth;

import io.railguard.sim.audit.AuditTrail;
import io.railguard.sim.engine.Simulation;
import io.railguard.sim.scenario.Scenario;
import io.railguard.sim.world.IncidentSchedule;
import io.railguard.sim.world.LocalCalendar;
import io.railguard.sim.world.OutcomeModel;
import io.railguard.sim.world.StatusApi;

/**
 * Fills a {@link GroundTruth}: at the start of every simulated minute of the arrival window it
 * evaluates {@link OutcomeModel#successProbability} for every (PSP, method, band, bank) under the
 * incidents, peak load and status-API overload of that moment. Ticks draw no randomness and change
 * no world state, so recording never changes a run's results.
 */
public final class GroundTruthRecorder {

    private final Simulation simulation;
    private final OutcomeModel model;
    private final IncidentSchedule incidents;
    private final LocalCalendar calendar;
    private final StatusApi statusApi;
    private final GroundTruth truth;
    private final int psps;
    private final int methods;
    private final int bands;
    private final int banks;

    public GroundTruthRecorder(Scenario scenario, Simulation simulation, OutcomeModel model, IncidentSchedule incidents,
            LocalCalendar calendar, StatusApi statusApi, AuditTrail audit) {
        this.simulation = simulation;
        this.model = model;
        this.incidents = incidents;
        this.calendar = calendar;
        this.statusApi = statusApi;
        this.psps = scenario.psps().size();
        this.methods = scenario.methods().size();
        this.bands = scenario.amountBands().size();
        this.banks = scenario.banks().size();
        this.truth = new GroundTruth(scenario.startMillis(), scenario.durationHours() * 60,
                scenario.psps().stream().map(Scenario.PspSpec::id).toList(),
                scenario.banks().stream().map(Scenario.BankSpec::id).toList(),
                scenario.methods().stream().map(Scenario.MethodSpec::method).toList(),
                bands, audit, simulation::now);
    }

    /** Schedules the first snapshot; each snapshot schedules the next. Call before the run starts. */
    public void start() {
        simulation.schedule(truth.startMillis(), () -> snapshot(0));
    }

    /** Counts an intent of this segment toward the traffic mix used by {@link GroundTruth#pspSuccessProbability}. */
    public void countIntent(int method, int band, int bank) {
        truth.addWeight(method, band, bank);
    }

    /** Ends the run: from now on ground truth may be read. */
    public GroundTruth finish() {
        truth.finish();
        return truth;
    }

    public GroundTruth truth() {
        return truth;
    }

    private void snapshot(int minute) {
        long now = simulation.now();
        boolean peak = calendar.isPeak(now);
        for (int b = 0; b < banks; b++) {
            boolean overloaded = statusApi.isOverloaded(b);
            for (int p = 0; p < psps; p++) {
                for (int m = 0; m < methods; m++) {
                    var conditions = incidents.conditions(p, b, m, now);
                    for (int band = 0; band < bands; band++) {
                        truth.set(minute, p, m, band, b,
                                model.successProbability(p, b, m, band, peak, overloaded, conditions));
                    }
                }
            }
        }
        if (minute + 1 < truth.minutes()) {
            simulation.schedule(truth.startMillis() + (minute + 1) * 60_000L, () -> snapshot(minute + 1));
        }
    }
}
