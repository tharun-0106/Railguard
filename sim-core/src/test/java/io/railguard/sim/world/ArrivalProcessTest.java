package io.railguard.sim.world;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import io.railguard.sim.scenario.Scenario;
import io.railguard.sim.scenario.TestScenarios;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

class ArrivalProcessTest {

    private final Scenario scenario = TestScenarios.baseline().withIntents(400_000);
    private final LocalCalendar calendar = LocalCalendar.of(scenario);

    @Test
    void expectedCountOverTheWindowIsTheScenarioIntents() {
        var arrivals = new ArrivalProcess(scenario, calendar, new SplittableRandom(1));

        assertThat(arrivals.expectedCountUntil(scenario.durationHours() * 3_600_000.0))
                .isCloseTo(400_000, within(1e-6 * 400_000));
    }

    @Test
    void arrivalsAreOrderedInsideTheWindowAndFollowTheDailyShape() {
        var arrivals = new ArrivalProcess(scenario, calendar, new SplittableRandom(2));
        long[] byHour = new long[24];
        long peak = 0;
        long count = 0;
        long previous = scenario.startMillis();
        for (long t = arrivals.next(); t >= 0; t = arrivals.next()) {
            assertThat(t).isBetween(previous, scenario.endMillis() - 1);
            previous = t;
            byHour[calendar.hourOfDay(t)]++;
            if (calendar.isPeak(t)) {
                peak++;
            }
            count++;
        }
        assertThat(arrivals.next()).isEqualTo(-1);

        // Poisson total: sd = sqrt(400k) ~ 632; allow 5 sd.
        assertThat(count).isBetween(400_000L - 3_200, 400_000L + 3_200);

        // Each hour within 5 sd of its expected count.
        for (int h = 0; h < 24; h++) {
            double from = h * 3_600_000.0;
            double expected = arrivals.expectedCountUntil(from + 3_600_000.0) - arrivals.expectedCountUntil(from);
            assertThat((double) byHour[h]).as("hour %d", h).isCloseTo(expected, within(5 * Math.sqrt(expected) + 1));
        }

        // Peak windows are 7.5 h of 24 but carry more than that share of traffic.
        assertThat(peak / (double) count).isGreaterThan(7.5 / 24 * 1.3);
    }

    @Test
    void peakMultiplierRaisesTheRateInsideWindows() {
        // Flat daily shape: any difference between 10:00-13:00 and 14:00-17:00 comes from the multiplier.
        Scenario flat = TestScenarios.baselineWith(
                "hourlyShape: [0.35, 0.20, 0.12, 0.08, 0.07, 0.10, 0.25, 0.50, 0.80, 1.00, 1.15, 1.20,\n"
                        + "                1.20, 1.10, 1.00, 0.95, 1.00, 1.10, 1.20, 1.30, 1.30, 1.15, 0.90, 0.60]",
                "hourlyShape: [1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1]");
        var arrivals = new ArrivalProcess(flat, LocalCalendar.of(flat), new SplittableRandom(3));

        double peak = arrivals.expectedCountUntil(13 * 3_600_000.0) - arrivals.expectedCountUntil(10 * 3_600_000.0);
        double offPeak = arrivals.expectedCountUntil(17 * 3_600_000.0) - arrivals.expectedCountUntil(14 * 3_600_000.0);

        assertThat(peak / offPeak).isCloseTo(1.15, within(1e-9));
    }
}
