package io.railguard.sim.world;

import static org.assertj.core.api.Assertions.assertThat;

import io.railguard.sim.scenario.TestScenarios;
import java.time.OffsetDateTime;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class LocalCalendarTest {

    private final LocalCalendar calendar = LocalCalendar.of(TestScenarios.baseline());

    @ParameterizedTest(name = "{0} -> hour {1}, peak {2}")
    @CsvSource({
        "2025-09-01T00:00:00+05:30, 0, false",
        "2025-09-01T09:59:59+05:30, 9, false",
        "2025-09-01T10:00:00+05:30, 10, true",
        "2025-09-01T12:59:59+05:30, 12, true",
        "2025-09-01T13:00:00+05:30, 13, false",
        "2025-09-01T16:59:00+05:30, 16, false",
        "2025-09-01T17:00:00+05:30, 17, true",
        "2025-09-01T21:29:59+05:30, 21, true",
        "2025-09-01T21:30:00+05:30, 21, false",
        "2025-09-01T23:59:59+05:30, 23, false",
        // Same instants written in UTC: local time still IST
        "2025-09-01T04:30:00Z, 10, true",
        "2025-09-01T16:00:00Z, 21, false",
        "2025-09-02T11:45:00Z, 17, true",
    })
    void hourAndPeakUseLocalTime(String instant, int hour, boolean peak) {
        long millis = OffsetDateTime.parse(instant).toInstant().toEpochMilli();

        assertThat(calendar.hourOfDay(millis)).isEqualTo(hour);
        assertThat(calendar.isPeak(millis)).isEqualTo(peak);
    }
}
