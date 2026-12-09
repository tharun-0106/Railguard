package io.railguard.sim.run;

/**
 * Outcome of one simulation run. Everything here is a function of (scenario, seed, selector); wall
 * time is measured by callers and never stored in a result.
 *
 * @param scenario      scenario name
 * @param seed          run seed
 * @param intents       payment intents that arrived
 * @param events        discrete events fired
 * @param records       records in the hashed result stream
 * @param resultsSha256 SHA-256 of the canonical result stream
 * @param calibration   calibration report
 */
public record SimulationResult(
        String scenario, long seed, long intents, long events, long records, String resultsSha256,
        CalibrationReport calibration) {}
