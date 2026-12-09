package io.railguard.sim.audit;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Result of auditing one run: per invariant, how many violations and the first few examples.
 *
 * @param results one entry per {@link Invariant}, in enum order
 * @param offset  local offset used to print times
 */
public record AuditReport(List<InvariantResult> results, ZoneOffset offset) {

    /** Examples kept per invariant. */
    public static final int EXAMPLES = 5;

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");

    /**
     * @param checked  false when this run did not check the invariant (R6 needs a second run)
     * @param count    violations found
     * @param examples up to {@link #EXAMPLES} of them, in the order found
     */
    public record InvariantResult(Invariant invariant, boolean checked, long count, List<Violation> examples) {
        public InvariantResult {
            Objects.requireNonNull(invariant, "invariant");
            examples = List.copyOf(examples);
        }
    }

    public AuditReport {
        results = List.copyOf(results);
        if (results.size() != Invariant.values().length) {
            throw new IllegalArgumentException("one result per invariant is required");
        }
        Objects.requireNonNull(offset, "offset");
    }

    public InvariantResult result(Invariant invariant) {
        return results.get(invariant.ordinal());
    }

    public long count(Invariant invariant) {
        return result(invariant).count();
    }

    public long totalViolations() {
        return results.stream().mapToLong(InvariantResult::count).sum();
    }

    /** No invariant was violated. */
    public boolean passed() {
        return totalViolations() == 0;
    }

    /**
     * This report with R6 checked: {@code firstSha256} and {@code secondSha256} are the results hashes
     * of two runs with the same seed, scenario and policy.
     */
    public AuditReport withDeterminism(String firstSha256, String secondSha256) {
        boolean same = firstSha256.equals(secondSha256);
        List<Violation> examples = same ? List.of()
                : List.of(new Violation(Invariant.R6, 0, 0, 0,
                        "rerun hash " + secondSha256 + " differs from " + firstSha256));
        List<InvariantResult> updated = new ArrayList<>(results);
        updated.set(Invariant.R6.ordinal(), new InvariantResult(Invariant.R6, true, same ? 0 : 1, examples));
        return new AuditReport(updated, offset);
    }

    /** Readable report: one line per invariant, then examples of each violated one. */
    public String render() {
        StringBuilder out = new StringBuilder();
        out.append(passed() ? "audit PASSED" : "audit FAILED: " + totalViolations() + " violation(s)").append('\n');
        for (InvariantResult r : results) {
            String status = !r.checked() ? "not checked" : r.count() == 0 ? "ok" : r.count() + " violation(s)";
            out.append(String.format(Locale.ROOT, "  %-3s %-16s %s%n", r.invariant(), status,
                    r.invariant().description()));
        }
        for (InvariantResult r : results) {
            if (r.count() == 0) {
                continue;
            }
            out.append(String.format(Locale.ROOT, "%n%s examples (first %d of %d):%n", r.invariant(),
                    r.examples().size(), r.count()));
            for (Violation v : r.examples()) {
                out.append(String.format(Locale.ROOT, "  %s  intent %d  attempt %d  %s%n",
                        v.timeMillis() == 0 ? "-" : TIME.format(Instant.ofEpochMilli(v.timeMillis()).atOffset(offset)),
                        v.intentId(), v.attemptId(), v.reason()));
            }
        }
        return out.toString();
    }
}
