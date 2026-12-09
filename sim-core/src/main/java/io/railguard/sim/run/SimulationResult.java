package io.railguard.sim.run;

import io.railguard.sim.audit.AuditFailedException;
import io.railguard.sim.audit.AuditReport;
import io.railguard.sim.metrics.RunMetrics;
import io.railguard.sim.truth.GroundTruth;

/**
 * Outcome of one simulation run. Everything here is a function of (scenario, seed, router); wall
 * time is measured by callers and never stored in a result.
 *
 * @param scenario      scenario name
 * @param seed          run seed
 * @param intents       payment intents that arrived
 * @param attempts      attempts made (first attempts and cascades)
 * @param statusChecks  status-API calls made by the router
 * @param events        discrete events fired
 * @param records       records in the hashed result stream
 * @param resultsSha256 SHA-256 of the canonical result stream
 * @param calibration   calibration report
 * @param audit         invariant audit of the run (R6 not yet checked: it needs a rerun)
 * @param groundTruth   simulator ground truth, for evaluation only
 * @param metrics       outcomes, resolution times and status-API load, for evaluation only
 */
public record SimulationResult(
        String scenario, long seed, long intents, long attempts, long statusChecks, long events, long records,
        String resultsSha256, CalibrationReport calibration, AuditReport audit, GroundTruth groundTruth,
        RunMetrics metrics) {

    /**
     * Returns this result if the audit passed.
     *
     * @throws AuditFailedException with the readable report if any invariant was violated
     */
    public SimulationResult requireClean() {
        if (!audit.passed()) {
            throw new AuditFailedException("run of " + scenario + " with seed " + seed + " broke invariants", audit);
        }
        return this;
    }
}
