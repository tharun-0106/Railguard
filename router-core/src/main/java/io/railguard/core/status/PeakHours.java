package io.railguard.core.status;

import java.util.List;
import java.util.Objects;

/**
 * NPCI peak hours (DESIGN §7) in local time with a fixed UTC offset: half-open windows
 * {@code [fromMinute, toMinute)} of the local day. Immutable.
 *
 * @param offsetSeconds local time minus UTC, in seconds
 * @param windows       local-time windows, each inside one day
 */
public record PeakHours(int offsetSeconds, List<Window> windows) {

    private static final int MINUTES_PER_DAY = 24 * 60;

    public PeakHours {
        windows = List.copyOf(Objects.requireNonNull(windows, "windows"));
    }

    /** No peak hours. */
    public static PeakHours none() {
        return new PeakHours(0, List.of());
    }

    /** A local window {@code [fromMinute, toMinute)}, minutes of the day, 0–1440. */
    public record Window(int fromMinute, int toMinute) {
        public Window {
            if (fromMinute < 0 || toMinute > MINUTES_PER_DAY || toMinute <= fromMinute) {
                throw new IllegalArgumentException("peak window must satisfy 0 <= from < to <= 1440: "
                        + fromMinute + "-" + toMinute);
            }
        }
    }

    public boolean isPeak(long epochMillis) {
        long local = epochMillis + offsetSeconds * 1000L;
        int minute = (int) Math.floorMod(Math.floorDiv(local, 60_000L), (long) MINUTES_PER_DAY);
        for (Window w : windows) {
            if (minute >= w.fromMinute() && minute < w.toMinute()) {
                return true;
            }
        }
        return false;
    }
}
