package io.railguard.experiments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class SimulateMainTest {

    private static final String BASELINE = Path.of("..", "scenarios", "baseline.yaml").toString();
    private static final Pattern SHA = Pattern.compile("results sha256 ([0-9a-f]{64})");

    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final ByteArrayOutputStream err = new ByteArrayOutputStream();

    private int run(String... args) {
        return SimulateMain.run(args, new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
    }

    @Test
    void parsesOptions() {
        var options = SimulateMain.parse(List.of("--scenario", "s.yaml", "--seed", "-3", "--intents", "1000"));

        assertThat(options.scenario()).isEqualTo(Path.of("s.yaml"));
        assertThat(options.seed()).isEqualTo(-3);
        assertThat(options.intents()).isEqualTo(1000);
    }

    @Test
    void defaultsToSeedOneAndTheScenariosIntentCount() {
        var options = SimulateMain.parse(List.of("--scenario", "s.yaml"));

        assertThat(options.seed()).isEqualTo(1);
        assertThat(options.intents()).isZero();
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', value = {
        "--seed 1|--scenario is required",
        "--scenario|--scenario needs a value",
        "--scenario s.yaml --intents 0|--intents must be at least 1",
        "--scenario s.yaml --seed x|--seed must be an integer",
        "--scenario s.yaml --bogus|unknown argument --bogus",
    })
    void rejectsBadArguments(String args, String message) {
        assertThatThrownBy(() -> SimulateMain.parse(List.of(args.split(" "))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(message);
        assertThat(run(args.split(" "))).isEqualTo(2);
    }

    @Test
    void runsTheBaselineAndPrintsCalibrationAndHash() {
        int exit = run("--scenario", BASELINE, "--seed", "5", "--intents", "50000");
        String printed = out.toString(StandardCharsets.UTF_8);

        assertThat(exit).as(printed).isZero();
        assertThat(printed).contains("scenario baseline", "calibration: PASS", "wall time");
        assertThat(SHA.matcher(printed).find()).isTrue();
    }

    @Test
    void sameArgumentsPrintTheSameHash() {
        run("--scenario", BASELINE, "--seed", "9", "--intents", "20000");
        run("--scenario", BASELINE, "--seed", "9", "--intents", "20000");
        Matcher m = SHA.matcher(out.toString(StandardCharsets.UTF_8));

        assertThat(m.find()).isTrue();
        String first = m.group(1);
        assertThat(m.find()).isTrue();
        assertThat(m.group(1)).isEqualTo(first);
    }

    @Test
    void invalidScenarioExitsWithUsageError() {
        assertThat(run("--scenario", "no-such.yaml")).isEqualTo(2);
        assertThat(err.toString(StandardCharsets.UTF_8)).contains("no-such.yaml");
    }
}
