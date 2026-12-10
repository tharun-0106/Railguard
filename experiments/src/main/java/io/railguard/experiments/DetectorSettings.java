package io.railguard.experiments;

import io.railguard.core.health.CusumDetector;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * The frozen outage-detector configuration (DESIGN §8.5): thresholds tuned on {@code scenarios/train}
 * by {@code --set train --tune}, written to {@code config/detector.yaml}, and read unchanged by every
 * other run (CLAUDE.md rule 8). The file is flat {@code key: value} YAML; unknown or missing keys fail.
 *
 * @param detector   the CUSUM configuration
 * @param probeShare ρ of the elimination wrapper, fixed before any run
 * @param provenance how the thresholds were chosen (set, seeds, intents, rule), for the report
 */
public record DetectorSettings(CusumDetector.Config detector, double probeShare, String provenance) {

    /** Where the frozen file lives, relative to the repository root. */
    public static final Path DEFAULT_FILE = Path.of("config", "detector.yaml");
    /** ρ, fixed before any run, not tuned. */
    public static final double PROBE_SHARE = 0.05;

    private static final List<String> KEYS = List.of("tunedOn", "shift", "alarmThreshold", "downThreshold",
            "recoveryThreshold", "cooldownMillis", "referenceHalfLifeMillis", "priorRate", "priorWeight", "minRate",
            "probeShare");

    public DetectorSettings {
        Objects.requireNonNull(detector, "detector");
        Objects.requireNonNull(provenance, "provenance");
        if (!(probeShare > 0 && probeShare < 0.25)) {
            throw new IllegalArgumentException("probeShare must be in (0, 0.25): " + probeShare);
        }
    }

    /** Reads a frozen file; a missing file asks for the tuning run. */
    public static DetectorSettings load(Path file) {
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException("no frozen detector config " + file
                    + "; run scripts\\experiments.cmd --set train --tune first");
        }
        try {
            return parse(Files.readString(file, StandardCharsets.UTF_8), file.toString());
        } catch (IOException e) {
            throw new IllegalArgumentException("cannot read " + file + ": " + e.getMessage(), e);
        }
    }

    static DetectorSettings parse(String text, String source) {
        Map<String, String> values = new LinkedHashMap<>();
        for (String raw : text.split("\n", -1)) {
            String line = raw.strip();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            int colon = line.indexOf(':');
            if (colon <= 0) {
                throw new IllegalArgumentException(source + ": expected 'key: value', got: " + line);
            }
            String key = line.substring(0, colon).strip();
            String value = line.substring(colon + 1).strip();
            if (!KEYS.contains(key)) {
                throw new IllegalArgumentException(source + ": unknown key " + key + "; known: " + KEYS);
            }
            if (values.put(key, unquote(value)) != null) {
                throw new IllegalArgumentException(source + ": key " + key + " repeated");
            }
        }
        for (String key : KEYS) {
            if (!values.containsKey(key)) {
                throw new IllegalArgumentException(source + ": missing key " + key);
            }
        }
        CusumDetector.Config c = new CusumDetector.Config(number(values, "shift", source),
                number(values, "alarmThreshold", source), number(values, "downThreshold", source),
                number(values, "recoveryThreshold", source), (long) number(values, "cooldownMillis", source),
                number(values, "referenceHalfLifeMillis", source), number(values, "priorRate", source),
                number(values, "priorWeight", source), number(values, "minRate", source));
        return new DetectorSettings(c, number(values, "probeShare", source), values.get("tunedOn"));
    }

    /** The file's text: a header comment, then one key per line. */
    String render() {
        CusumDetector.Config c = detector;
        return String.format(Locale.ROOT, """
                # Frozen outage-detector configuration (DESIGN §8.5). Written by
                # `scripts\\experiments.cmd --set train --tune`; do not edit by hand. Every other run reads it.
                # Only shift and alarmThreshold were tuned (on scenarios/train); the rest was fixed before any run.
                tunedOn: "%s"
                shift: %s
                alarmThreshold: %s
                downThreshold: %s
                recoveryThreshold: %s
                cooldownMillis: %d
                referenceHalfLifeMillis: %s
                priorRate: %s
                priorWeight: %s
                minRate: %s
                probeShare: %s
                """, provenance.replace("\"", "'"), num(c.shift()), num(c.alarmThreshold()), num(c.downThreshold()),
                num(c.recoveryThreshold()), c.cooldownMillis(), num(c.referenceHalfLifeMillis()), num(c.priorRate()),
                num(c.priorWeight()), num(c.minRate()), num(probeShare));
    }

    void write(Path file) {
        ResultsWriter.write(file, render());
    }

    /** Short description for reports, e.g. "δ = 0.05, h₁ = 8, h₂ = 16". */
    String describe() {
        return String.format(Locale.ROOT, "δ = %s, h₁ = %s, h₂ = %s, h_r = %s, cool-down %d min, ρ = %s",
                num(detector.shift()), num(detector.alarmThreshold()), num(detector.downThreshold()),
                num(detector.recoveryThreshold()), detector.cooldownMillis() / 60_000, num(probeShare));
    }

    private static String unquote(String v) {
        return v.length() >= 2 && v.startsWith("\"") && v.endsWith("\"") ? v.substring(1, v.length() - 1) : v;
    }

    private static double number(Map<String, String> values, String key, String source) {
        try {
            return Double.parseDouble(values.get(key));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(source + ": " + key + " must be a number: " + values.get(key));
        }
    }

    static String num(double v) {
        if (v == Math.rint(v) && Math.abs(v) < 1e15) {
            return Long.toString((long) v);
        }
        return Double.toString(v);
    }
}
