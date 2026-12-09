package io.railguard.sim.run;

import io.railguard.sim.scenario.Scenario;
import io.railguard.sim.world.ObservationListener;
import io.railguard.sim.world.PaymentWorld;
import io.railguard.sim.world.PspSelector;
import io.railguard.sim.world.UniformPspSelector;

/** Runs one scenario with one seed. */
public final class SimulationRunner {

    private SimulationRunner() {}

    /** Calibration run: PSPs chosen uniformly at random, nobody listening. */
    public static SimulationResult run(Scenario scenario, long seed) {
        return run(scenario, seed, UniformPspSelector.factory(), ObservationListener.NONE);
    }

    public static SimulationResult run(Scenario scenario, long seed, PspSelector.Factory selector,
            ObservationListener listener) {
        PaymentWorld world = new PaymentWorld(scenario, seed, selector, listener);
        world.run();
        return new SimulationResult(scenario.name(), seed, world.intents(), world.simulation().processedEvents(),
                world.hashedRecords(), world.resultsSha256(), CalibrationReport.of(scenario, world.stats()));
    }
}
