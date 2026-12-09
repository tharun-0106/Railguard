package io.railguard.experiments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ExperimentsMainTest {

    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final ByteArrayOutputStream err = new ByteArrayOutputStream();

    private int run(String... args) {
        return ExperimentsMain.run(args,
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
    }

    @Test
    void parsesDocumentedCommandLines() {
        assertThat(ExperimentsMain.parse(List.of("--set", "holdout", "--policies", "all", "--seeds", "50")))
                .isEqualTo(new ExperimentsMain.Options("holdout", "all", 50, false, false));
        assertThat(ExperimentsMain.parse(List.of("--set", "train", "--tune")))
                .isEqualTo(new ExperimentsMain.Options("train", "all", 1, true, false));
    }

    @Test
    void placeholderRunsNothingAndSucceeds() {
        int code = run("--set", "holdout", "--policies", "all", "--seeds", "50");

        assertThat(code).isZero();
        assertThat(out.toString(StandardCharsets.UTF_8))
                .contains("set=holdout policies=all seeds=50 tune=false")
                .contains("nothing was run");
    }

    @Test
    void helpPrintsUsage() {
        assertThat(run("--help")).isZero();
        assertThat(out.toString(StandardCharsets.UTF_8)).startsWith("usage:");
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource(delimiter = '|', value = {
        "--set validation        | --set must be train or holdout",
        "--seeds 0               | --seeds must be a positive integer",
        "--seeds many            | --seeds must be a positive integer",
        "--seeds                 | --seeds needs a value",
        "--set holdout --tune    | --tune is only allowed on --set train",
        "--fast                  | unknown argument --fast",
    })
    void rejectsBadArguments(String commandLine, String message) {
        List<String> args = List.of(commandLine.split(" "));

        assertThatThrownBy(() -> ExperimentsMain.parse(args)).hasMessageContaining(message);
        assertThat(run(args.toArray(String[]::new))).isEqualTo(2);
        assertThat(err.toString(StandardCharsets.UTF_8)).contains(message);
    }
}
