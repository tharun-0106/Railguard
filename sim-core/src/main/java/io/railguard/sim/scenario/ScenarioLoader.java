package io.railguard.sim.scenario;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * Reads scenario YAML into a validated {@link Scenario}. Strict: unknown fields, missing fields and
 * nulls are errors, so a typo in a scenario file fails loudly instead of silently using a default.
 */
public final class ScenarioLoader {

    private final ObjectMapper mapper = YAMLMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .build();

    /**
     * Loads a scenario file.
     *
     * @throws ScenarioException if the file cannot be read or is not a valid scenario
     */
    public Scenario load(Path file) {
        try (InputStream in = Files.newInputStream(file)) {
            return mapper.readValue(in, Scenario.class);
        } catch (IOException e) {
            throw new ScenarioException("cannot read scenario " + file + ": " + e.getMessage(), e);
        } catch (UncheckedIOException | JacksonException e) {
            throw new ScenarioException("invalid scenario " + file + ": " + rootMessage(e), e);
        }
    }

    /** Parses scenario YAML from a string; {@code source} names it in error messages. */
    public Scenario parse(String yaml, String source) {
        try {
            return mapper.readValue(yaml, Scenario.class);
        } catch (JacksonException e) {
            throw new ScenarioException("invalid scenario " + source + ": " + rootMessage(e), e);
        }
    }

    private static String rootMessage(Throwable e) {
        Throwable root = e;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        String message = root == e ? e.getMessage() : root.getMessage() + " (" + e.getMessage() + ")";
        return message;
    }
}
