package io.railguard.sim.world;

/**
 * Incident effects that apply to one attempt, fixed when the attempt is created. Neutral values
 * ({@link #NONE}) leave the scenario's base behaviour unchanged.
 *
 * @param pspTechAdd             added to the PSP-side technical-decline probability
 * @param bankTechAdd            added to the bank-side technical-decline probability
 * @param timeoutAdd             added to the timeout probability
 * @param pendingAdd             added to the pending probability
 * @param pendingSuccess         probability a pending attempt eventually succeeds, or NaN for the bank's own
 * @param pendingDelayMultiplier multiplies the pending-to-final delay
 * @param latencyMultiplier      multiplies the response latency
 */
public record Conditions(
        double pspTechAdd, double bankTechAdd, double timeoutAdd, double pendingAdd, double pendingSuccess,
        double pendingDelayMultiplier, double latencyMultiplier) {

    public static final Conditions NONE = new Conditions(0, 0, 0, 0, Double.NaN, 1, 1);

    public boolean overridesPendingSuccess() {
        return !Double.isNaN(pendingSuccess);
    }
}
