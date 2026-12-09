package io.railguard.sim.world;

import io.railguard.sim.scenario.Scenario;
import java.util.List;

/** Local time of day (fixed UTC offset) and peak windows, at minute resolution. Immutable. */
public final class LocalCalendar {

    private static final int MINUTES_PER_DAY = 24 * 60;

    private final long offsetMillis;
    private final boolean[] peakMinute = new boolean[MINUTES_PER_DAY];

    public LocalCalendar(int offsetSeconds, List<Scenario.PeakWindow> peakWindows) {
        this.offsetMillis = offsetSeconds * 1000L;
        for (Scenario.PeakWindow window : peakWindows) {
            for (int m = window.fromMinute(); m < window.toMinute(); m++) {
                peakMinute[m] = true;
            }
        }
    }

    public static LocalCalendar of(Scenario scenario) {
        return new LocalCalendar(scenario.startTime().getOffset().getTotalSeconds(), scenario.peakWindows());
    }

    /** Local minute of day, 0–1439. */
    public int minuteOfDay(long epochMillis) {
        return (int) Math.floorMod(Math.floorDiv(epochMillis + offsetMillis, 60_000L), (long) MINUTES_PER_DAY);
    }

    /** Local hour of day, 0–23. */
    public int hourOfDay(long epochMillis) {
        return minuteOfDay(epochMillis) / 60;
    }

    public boolean isPeak(long epochMillis) {
        return peakMinute[minuteOfDay(epochMillis)];
    }
}
