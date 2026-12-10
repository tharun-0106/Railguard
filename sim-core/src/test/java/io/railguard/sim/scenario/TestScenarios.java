package io.railguard.sim.scenario;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** The repository's scenario files, read from the module's parent directory (Surefire runs in the module). */
public final class TestScenarios {

    public static final Path BASELINE = Path.of("..", "scenarios", "baseline.yaml");

    private TestScenarios() {}

    /** The baseline's text with LF line endings, whatever the checkout's (edits below match on "\n"). */
    public static String baselineYaml() {
        try {
            return Files.readString(BASELINE).replace("\r\n", "\n");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static Scenario baseline() {
        return new ScenarioLoader().load(BASELINE);
    }

    /** Baseline with one exact text replacement, which must occur in the file. */
    public static Scenario baselineWith(String target, String replacement) {
        return new ScenarioLoader().parse(replaceOnce(baselineYaml(), target, replacement), "baseline (edited)");
    }

    public static String replaceOnce(String text, String target, String replacement) {
        int at = text.indexOf(target);
        if (at < 0 || text.indexOf(target, at + 1) >= 0) {
            throw new IllegalArgumentException("expected exactly one occurrence of: " + target);
        }
        return text.substring(0, at) + replacement + text.substring(at + target.length());
    }
}
