package io.railguard.service.config;

import static org.assertj.core.api.Assertions.assertThat;

import io.railguard.service.support.TestProperties;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

/**
 * The live router must run the outage detector the experiments froze (DESIGN §8.5): its defaults in
 * {@code application.yml} must equal {@code config/detector.yaml}, which only train-set tuning writes.
 */
class DetectorSettingsDriftTest {

    @Test
    void liveDefaultsEqualTheFrozenDetectorConfiguration() throws IOException {
        Path frozen = Path.of("..", "config", "detector.yaml");
        Map<String, Object> f = new Yaml().load(Files.readString(frozen));
        RailguardProperties.Detector live = TestProperties.defaults().detector();

        assertThat(live.shift()).isEqualTo(number(f, "shift"));
        assertThat(live.alarmThreshold()).isEqualTo(number(f, "alarmThreshold"));
        assertThat(live.downThreshold()).isEqualTo(number(f, "downThreshold"));
        assertThat(live.recoveryThreshold()).isEqualTo(number(f, "recoveryThreshold"));
        assertThat((double) live.cooldown().toMillis()).isEqualTo(number(f, "cooldownMillis"));
        assertThat((double) live.referenceHalfLife().toMillis()).isEqualTo(number(f, "referenceHalfLifeMillis"));
        assertThat(live.priorRate()).isEqualTo(number(f, "priorRate"));
        assertThat(live.priorWeight()).isEqualTo(number(f, "priorWeight"));
        assertThat(live.minRate()).isEqualTo(number(f, "minRate"));
        assertThat(live.probeShare()).isEqualTo(number(f, "probeShare"));
    }

    private static double number(Map<String, Object> yaml, String key) {
        return ((Number) yaml.get(key)).doubleValue();
    }
}
