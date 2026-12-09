package io.railguard.sim.run;

import io.railguard.sim.audit.Auditor;
import io.railguard.sim.scenario.Scenario;
import io.railguard.sim.world.ObservationListener;
import io.railguard.sim.world.PaymentWorld;
import io.railguard.sim.world.SimRouter;
import io.railguard.sim.world.UniformRouter;

/** Runs one scenario with one seed. Every run is audited; callers fail on violations with {@link SimulationResult#requireClean()}. */
public final class SimulationRunner {

    private SimulationRunner() {}

    /** Calibration run: PSPs chosen uniformly at random, nobody listening. */
    public static SimulationResult run(Scenario scenario, long seed) {
        return run(scenario, seed, UniformRouter.factory(), ObservationListener.NONE);
    }

    public static SimulationResult run(Scenario scenario, long seed, SimRouter.Factory router,
            ObservationListener listener) {
        Auditor auditor = Auditor.forScenario(scenario);
        PaymentWorld world = new PaymentWorld(scenario, seed, router, listener, auditor);
        world.run();
        return new SimulationResult(scenario.name(), seed, world.intents(), world.attempts(), world.statusChecks(),
                world.simulation().processedEvents(), world.hashedRecords(), world.resultsSha256(),
                CalibrationReport.of(scenario, world.stats()), auditor.report(), world.groundTruth(), world.metrics());
    }
}
