package io.railguard.loadtest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class LoadProfileTest {

    // warm-up [0, 30); blocks of 85 s from 30 s: ramp [30, 40), hold [40, 100), gap [100, 115); then [115, 200)
    private final LoadProfile profile = new LoadProfile(List.of(100, 200), Duration.ofSeconds(30),
            Duration.ofSeconds(10), Duration.ofSeconds(60), Duration.ofSeconds(15));

    @ParameterizedTest(name = "{0} ms -> phase {1}, block {2}")
    @CsvSource({
            "-5, -1, 0",
            "0, -1, 0",
            "29999, -1, 0",
            "30000, -1, 0",
            "39999, -1, 0",
            "40000, 0, 0",
            "99999, 0, 0",
            "100000, -1, 0",
            "114999, -1, 0",
            "115000, -1, 1",
            "125000, 1, 1",
            "184999, 1, 1",
            "185000, -1, 1",
            "200000, -1, 1",
            "999999, -1, 1"
    })
    void mapsElapsedTimeToHoldsAndBlocks(long elapsed, int phase, int block) {
        assertThat(profile.phaseAt(elapsed)).isEqualTo(phase);
        assertThat(profile.blockAt(elapsed)).isEqualTo(block);
    }

    @Test
    void durations() {
        assertThat(profile.blockMillis()).isEqualTo(85_000);
        assertThat(profile.totalMillis()).isEqualTo(200_000);
        assertThat(profile.holdStartMillis(0)).isEqualTo(40_000);
        assertThat(profile.holdStartMillis(1)).isEqualTo(125_000);
        assertThat(profile.rate(1)).isEqualTo(200);
    }

    @Test
    void withoutWarmUpRampOrGapTheWholeRunIsMeasured() {
        LoadProfile p = new LoadProfile(List.of(50), Duration.ZERO, Duration.ZERO, Duration.ofSeconds(5),
                Duration.ZERO);
        assertThat(p.phaseAt(0)).isZero();
        assertThat(p.phaseAt(4_999)).isZero();
        assertThat(p.phaseAt(5_000)).isEqualTo(LoadProfile.WARM_UP);
    }

    @Test
    void rejectsBadLadders() {
        Duration s = Duration.ofSeconds(1);
        assertThatThrownBy(() -> new LoadProfile(List.of(), Duration.ZERO, Duration.ZERO, s, Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new LoadProfile(List.of(10, 0), Duration.ZERO, Duration.ZERO, s, Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new LoadProfile(List.of(10), Duration.ZERO, Duration.ZERO, Duration.ZERO,
                Duration.ZERO)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new LoadProfile(List.of(10), s.negated(), Duration.ZERO, s, Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void defaultsWithoutProperties() {
        LoadProfile p = LoadProfile.fromSystemProperties();
        assertThat(p.levels()).isEqualTo(LoadProfile.DEFAULT_LEVELS);
        assertThat(p.warmUp()).isEqualTo(Duration.ofSeconds(30));
        assertThat(p.hold()).isEqualTo(Duration.ofSeconds(60));
    }
}
