package io.railguard.sim.scenario;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * Reads scenario YAML into a validated {@link Scenario}. Strict: unknown fields, missing fields and
 * nulls are errors, so a typo in a scenario file fails loudly instead of silently using a default.
 *
 * <p>A file may start from another with {@code base: <path relative to the file>}. Every top-level key
 * the file sets replaces the base's key as a whole (no deep merge); the rest is taken from the base.
 * One level only: a base must not have a base of its own.
 */
public final class ScenarioLoader {

    static final String BASE = "base";

    private final ObjectMapper mapper = YAMLMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .build();

    /**
     * Loads a scenario file.
     *
     * @throws ScenarioException if the file or its base cannot be read or is not a valid scenario
     */
    public Scenario load(Path file) {
        ObjectNode tree = readObject(file);
        return bind(resolveBase(tree, file.toAbsolutePath().getParent(), file.toString()), file.toString());
    }

    /**
     * Parses scenario YAML from a string; {@code source} names it in error messages. A {@code base}
     * key is resolved against the working directory.
     */
    public Scenario parse(String yaml, String source) {
        return parse(yaml, source, Path.of(""));
    }

    /** Parses scenario YAML from a string, resolving a {@code base} key against {@code baseDir}. */
    public Scenario parse(String yaml, String source, Path baseDir) {
        ObjectNode tree;
        try {
            tree = asObject(mapper.readTree(yaml), source);
        } catch (JacksonException e) {
            throw new ScenarioException("invalid scenario " + source + ": " + rootMessage(e), e);
        }
        return bind(resolveBase(tree, baseDir.toAbsolutePath(), source), source);
    }

    private ObjectNode resolveBase(ObjectNode tree, Path dir, String source) {
        JsonNode baseRef = tree.remove(BASE);
        if (baseRef == null) {
            return tree;
        }
        if (!baseRef.isString() || baseRef.asString().isBlank()) {
            throw new ScenarioException("invalid scenario " + source + ": base must be a file path");
        }
        Path baseFile = dir.resolve(baseRef.asString()).normalize();
        ObjectNode merged = readObject(baseFile);
        if (merged.has(BASE)) {
            throw new ScenarioException("invalid scenario " + source + ": its base " + baseFile
                    + " has a base of its own; only one level is allowed");
        }
        for (var entry : tree.properties()) {
            merged.set(entry.getKey(), entry.getValue());
        }
        return merged;
    }

    private ObjectNode readObject(Path file) {
        try (InputStream in = Files.newInputStream(file)) {
            return asObject(mapper.readTree(in), file.toString());
        } catch (IOException e) {
            throw new ScenarioException("cannot read scenario " + file + ": " + e.getMessage(), e);
        } catch (UncheckedIOException | JacksonException e) {
            throw new ScenarioException("invalid scenario " + file + ": " + rootMessage(e), e);
        }
    }

    private static ObjectNode asObject(JsonNode node, String source) {
        if (node instanceof ObjectNode object) {
            return object;
        }
        throw new ScenarioException("invalid scenario " + source + ": top level must be a mapping");
    }

    private Scenario bind(ObjectNode tree, String source) {
        try {
            return mapper.treeToValue(tree, Scenario.class);
        } catch (JacksonException e) {
            throw new ScenarioException("invalid scenario " + source + ": " + rootMessage(e), e);
        }
    }

    private static String rootMessage(Throwable e) {
        Throwable root = e;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        return root == e ? e.getMessage() : root.getMessage() + " (" + e.getMessage() + ")";
    }
}
