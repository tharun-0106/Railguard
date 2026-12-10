package io.railguard.experiments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class AuditMainTest {

    private static final String SCENARIOS = Path.of("..", "scenarios").toString();

    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final ByteArrayOutputStream err = new ByteArrayOutputStream();

    private int run(String... args) {
        return AuditMain.run(args, new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
    }

    @Test
    void defaults() {
        var options = AuditMain.parse(List.of());

        assertThat(options.set()).isEqualTo("all");
        assertThat(options.seeds()).isEqualTo(1);
        assertThat(options.intents()).isZero();
        assertThat(options.router()).isEqualTo("fixed:psp-a");
        assertThat(options.dir()).isEqualTo(Path.of("scenarios"));
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', value = {
        "--set dev|--set must be all, train or holdout",
        "--seeds 0|--seeds must be between 1",
        "--intents x|--intents must be an integer",
        "--router|--router needs a value",
        "--bogus|unknown argument --bogus",
    })
    void rejectsBadArguments(String args, String message) {
        assertThatThrownBy(() -> AuditMain.parse(List.of(args.split(" "))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(message);
        assertThat(run(args.split(" "))).isEqualTo(2);
    }

    @Test
    void auditsEveryScenarioOfBothSetsAndPasses() {
        int code = run("--dir", SCENARIOS, "--intents", "3000");
        String text = out.toString(StandardCharsets.UTF_8);

        assertThat(code).as(text).isZero();
        assertThat(text.lines().filter(l -> l.endsWith(" PASS"))).hasSize(19);
        assertThat(text).contains("baseline baseline", "train    pending_surge", "holdout  upi_2025_03_replay",
                "upi-network-disruption", "holdout  quiet_day", "PASS: 19 runs");
    }

    @Test
    void unknownRouterPspIsAnArgumentError() {
        assertThat(run("--dir", SCENARIOS, "--set", "train", "--router", "fixed:psp-z")).isEqualTo(2);
        assertThat(err.toString(StandardCharsets.UTF_8)).contains("unknown PSP psp-z");
    }

    @Test
    void missingScenarioDirectoryIsAnError(@TempDir Path empty) {
        assertThat(run("--dir", empty.toString(), "--set", "train")).isEqualTo(2);
        assertThat(err.toString(StandardCharsets.UTF_8)).contains("no scenario directory");
    }

    @Test
    void invalidScenarioIsAnError(@TempDir Path dir) throws IOException {
        Files.createDirectories(dir.resolve("train"));
        Files.writeString(dir.resolve("train").resolve("bad.yaml"), "name: bad\n");

        assertThat(run("--dir", dir.toString(), "--set", "train")).isEqualTo(2);
        assertThat(err.toString(StandardCharsets.UTF_8)).contains("invalid scenario");
    }
}
