package io.railguard.sim.world;

import io.railguard.sim.scenario.Scenario;
import java.util.ArrayList;
import java.util.List;
import java.util.random.RandomGenerator;

/**
 * Non-homogeneous Poisson arrivals with a piecewise-constant rate: the scenario's hourly shape,
 * multiplied inside peak windows, scaled so the expected count over the window is
 * {@code scenario.intents()}. Arrivals are drawn exactly (exponential unit mass walked across rate
 * pieces) and lazily, one at a time.
 */
public final class ArrivalProcess {

    private final long startMillis;
    private final double[] pieceStart; // ms offsets from start
    private final double[] pieceEnd;
    private final double[] pieceRate; // arrivals per ms
    private final RandomGenerator rng;
    private int piece;
    private double t; // ms offset from start of the last arrival

    public ArrivalProcess(Scenario scenario, LocalCalendar calendar, RandomGenerator rng) {
        this.startMillis = scenario.startMillis();
        this.rng = rng;
        int minutes = scenario.durationHours() * 60;
        List<double[]> pieces = new ArrayList<>(); // {startMinute, endMinute, weight}
        for (int m = 0; m < minutes; m++) {
            long at = startMillis + m * 60_000L;
            double w = scenario.arrivals().hourlyShape().get(calendar.hourOfDay(at))
                    * (calendar.isPeak(at) ? scenario.arrivals().peakMultiplier() : 1.0);
            if (!pieces.isEmpty() && pieces.getLast()[2] == w) {
                pieces.getLast()[1] = m + 1;
            } else {
                pieces.add(new double[] {m, m + 1, w});
            }
        }
        double mass = 0; // weight × minutes
        for (double[] p : pieces) {
            mass += p[2] * (p[1] - p[0]);
        }
        if (!(mass > 0)) {
            throw new IllegalArgumentException("arrival rate is zero over the whole run window");
        }
        int n = pieces.size();
        pieceStart = new double[n];
        pieceEnd = new double[n];
        pieceRate = new double[n];
        for (int i = 0; i < n; i++) {
            double[] p = pieces.get(i);
            pieceStart[i] = p[0] * 60_000.0;
            pieceEnd[i] = p[1] * 60_000.0;
            pieceRate[i] = scenario.intents() * p[2] / (mass * 60_000.0);
        }
    }

    /** Expected arrivals between window start and {@code offsetMillis} after it. */
    public double expectedCountUntil(double offsetMillis) {
        double total = 0;
        for (int i = 0; i < pieceRate.length && pieceStart[i] < offsetMillis; i++) {
            total += pieceRate[i] * (Math.min(pieceEnd[i], offsetMillis) - pieceStart[i]);
        }
        return total;
    }

    /** Epoch millis of the next arrival, or {@code -1} once the window is exhausted. */
    public long next() {
        double remaining = -Math.log(1.0 - rng.nextDouble()); // Exp(1) mass
        while (piece < pieceRate.length) {
            double capacity = pieceRate[piece] * (pieceEnd[piece] - t);
            if (remaining < capacity) {
                t += remaining / pieceRate[piece];
                return startMillis + (long) Math.floor(t);
            }
            remaining -= capacity;
            piece++;
            if (piece < pieceRate.length) {
                t = pieceStart[piece];
            }
        }
        return -1;
    }
}
