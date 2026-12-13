package io.railguard.loadtest;

import io.railguard.loadtest.LatencyRecorder.Endpoint;
import io.railguard.loadtest.LatencyRecorder.Stats;
import io.railguard.loadtest.MachineSpecs.Spec;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.OptionalInt;

/**
 * Turns a load-test run into the per-level latency table: a generated section of {@code docs/RESULTS.md}
 * (between {@code <!-- BEGIN/END GENERATED live-loadtest -->}) and {@code docs/results/live-loadtest.csv}.
 *
 * <p>A level is sustainable when {@code /v1/route} p99 is at most {@link Slo#routeP99Micros} and at most
 * {@link Slo#maxErrorRate} of its requests (all endpoints) failed. The max sustainable rate is the
 * highest level that passes with every lower level passing too. A level is saturated when more than
 * {@link Slo#saturationErrorRate} of its requests failed or its OK routes per second fell below
 * {@link Slo#saturationThroughputShare} of the offered rate; the ladder runs past SLO failures and
 * stops after the first saturated level, so the table shows the whole latency curve.
 */
final class LatencyReport {

    static final String LABEL = "live-loadtest";

    record Slo(long routeP99Micros, double maxErrorRate, double saturationErrorRate,
            double saturationThroughputShare) {
        static final Slo DEFAULT = new Slo(50_000, 0.001, 0.01, 0.95);
    }

    enum Verdict {
        PASS, FAIL, NOT_RUN
    }

    /**
     * One level's measured hold; {@code run} is false when the ladder stopped before it. Latency and
     * request counts are of requests that started in the hold; {@code routesDone} counts OK routes that
     * finished in it, whenever they started.
     */
    record Level(int index, int offered, double holdSeconds, boolean run, Stats route, Stats outcome, Stats webhook,
            Stats total, long routesDone) {

        double errorRate() {
            return total.count() == 0 ? 0 : (double) total.errors() / total.count();
        }

        /** Requests sent per second (all endpoints). */
        double requestsPerSecond() {
            return total.count() / holdSeconds;
        }

        /** Routing decisions the router completed per second, OK only. */
        double routesPerSecond() {
            return routesDone / holdSeconds;
        }

        /** Whether the router could not keep up at this level (it ran, and erred or fell behind). */
        boolean saturated(Slo slo) {
            return verdict(slo) != Verdict.NOT_RUN && (errorRate() > slo.saturationErrorRate()
                    || routesPerSecond() < slo.saturationThroughputShare() * offered);
        }

        Verdict verdict(Slo slo) {
            if (!run || route.count() == 0) {
                return Verdict.NOT_RUN;
            }
            return route.p99() <= slo.routeP99Micros() && errorRate() <= slo.maxErrorRate() ? Verdict.PASS
                    : Verdict.FAIL;
        }
    }

    /** How the run was set up, for the text around the table. */
    record Setup(String mode, long seed, String date, String gatlingVersion, String postgres, String serviceJvm,
            List<Spec> machine) {}

    private LatencyReport() {}

    /** The levels of a run; levels at or after {@code firstNotRun} are marked not run. */
    static List<Level> levels(LoadProfile profile, LatencyRecorder recorder, int firstNotRun) {
        List<Level> out = new ArrayList<>();
        double hold = profile.hold().toMillis() / 1000.0;
        for (int i = 0; i < profile.size(); i++) {
            out.add(new Level(i, profile.rate(i), hold, i < firstNotRun, recorder.stats(i, Endpoint.ROUTE),
                    recorder.stats(i, Endpoint.OUTCOME), recorder.stats(i, Endpoint.WEBHOOK), recorder.total(i),
                    recorder.completedOk(i, Endpoint.ROUTE)));
        }
        return out;
    }

    /** Index of the highest level that passes with all lower levels passing, if any. */
    static OptionalInt maxSustainable(List<Level> levels, Slo slo) {
        int best = -1;
        for (Level l : levels) {
            if (l.verdict(slo) != Verdict.PASS) {
                break;
            }
            best = l.index();
        }
        return best < 0 ? OptionalInt.empty() : OptionalInt.of(best);
    }

    /** Index of the highest level that ran unsaturated with all lower levels unsaturated, if any. */
    static OptionalInt highestUnsaturated(List<Level> levels, Slo slo) {
        int best = -1;
        for (Level l : levels) {
            if (l.verdict(slo) == Verdict.NOT_RUN || l.saturated(slo)) {
                break;
            }
            best = l.index();
        }
        return best < 0 ? OptionalInt.empty() : OptionalInt.of(best);
    }

    static String markdown(List<Level> levels, Slo slo, LoadProfile profile, Setup setup) {
        StringBuilder b = new StringBuilder();
        b.append("<!-- BEGIN GENERATED ").append(LABEL).append(" -->\n");
        b.append("## Live service: decision latency and throughput\n\n");
        b.append("Reproduce with `scripts\\loadtest.cmd` (`scripts/loadtest.sh`). This run: ").append(setup.mode())
                .append(", ").append(setup.date()).append(". Gatling ").append(setup.gatlingVersion()).append(", open model: one virtual user per ")
                .append("payment intent, drawn from the baseline world (`scenarios/baseline.yaml`, seed ")
                .append(setup.seed()).append("): `POST /v1/route`, then `POST /v1/outcomes` with the outcome model's ")
                .append("response; a technical decline that may cascade routes again; pending and timeout attempts get ")
                .append("their final outcome by `POST /v1/webhooks/{psp}` 2–20 s later. After an unmeasured ")
                .append(seconds(profile.warmUp().toMillis())).append(" warm-up at the first level's rate, each ")
                .append("level ramps for ")
                .append(seconds(profile.ramp().toMillis())).append(", holds for ")
                .append(seconds(profile.hold().toMillis())).append(" and pauses ")
                .append(seconds(profile.gap().toMillis())).append(" before the next; only requests started in the ")
                .append("hold are measured. Latency is client-side (request sent to response handled), in ms.\n\n");
        b.append(String.format(Locale.ROOT, "A level is **sustainable** when route p99 ≤ %d ms and errors "
                + "(non-2xx, timeout or connection failure, all endpoints) ≤ %s%%. A level is **saturated** when "
                + "errors exceed %s%% or routes done/s (OK routes that finished in the hold) fall below %.0f%% of "
                + "the offered rate, i.e. requests queue faster than the router clears them. The ladder runs past "
                + "SLO failures and stops after the first saturated level.%n%n", slo.routeP99Micros() / 1000,
                pct(slo.maxErrorRate()), pct(slo.saturationErrorRate()), slo.saturationThroughputShare() * 100));
        b.append("| Offered intents/s | HTTP req/s sent | Routes done/s | Route p50 | Route p99 | Route p999 | Route max ")
                .append("| Outcome p50 | Outcome p99 | Outcome p999 | Requests | Errors | SLO |\n");
        b.append("| ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | --- |\n");
        for (Level l : levels) {
            Verdict v = l.verdict(slo);
            if (v == Verdict.NOT_RUN) {
                b.append("| ").append(l.offered()).append(" | — | — | — | — | — | — | — | — | — | — | — | not run |\n");
                continue;
            }
            b.append(String.format(Locale.ROOT,
                    "| %d | %.0f | %.0f | %s | %s | %s | %s | %s | %s | %s | %d | %d (%s%%) | %s |%n", l.offered(),
                    l.requestsPerSecond(), l.routesPerSecond(), ms(l.route().p50()), ms(l.route().p99()),
                    ms(l.route().p999()), ms(l.route().max()), ms(l.outcome().p50()), ms(l.outcome().p99()),
                    ms(l.outcome().p999()), l.total().count(), l.total().errors(), pct(l.errorRate()),
                    v == Verdict.PASS ? "pass" : l.saturated(slo) ? "**fail**, saturated" : "**fail**"));
        }
        b.append('\n');
        appendMaxSustainable(b, levels, slo);
        OptionalInt unsaturated = highestUnsaturated(levels, slo);
        boolean anySaturated = levels.stream().anyMatch(l -> l.saturated(slo));
        if (unsaturated.isPresent()) {
            Level l = levels.get(unsaturated.getAsInt());
            b.append(String.format(Locale.ROOT, "**Throughput limit: %d intents/s** (%.0f HTTP req/s), the highest "
                    + "level the router kept up with (%s). Route p50 / p99 / p999 there: %s / %s / %s ms.%n%n",
                    l.offered(), l.requestsPerSecond(),
                    anySaturated ? "the next level saturated" : "no level saturated, so the limit is higher",
                    ms(l.route().p50()), ms(l.route().p99()), ms(l.route().p999())));
        } else if (anySaturated) {
            b.append("**Throughput limit:** the first level already saturated.\n\n");
        }
        b.append("Machine (load generator and service on the same host, sharing its CPU):\n\n");
        for (Spec s : setup.machine()) {
            b.append("- ").append(s.name()).append(": ").append(s.value()).append('\n');
        }
        b.append("- Postgres: ").append(setup.postgres()).append('\n');
        b.append("- Service JVM: ").append(setup.serviceJvm()).append('\n');
        b.append("\nPer-level CSV: `docs/results/live-loadtest.csv`.\n");
        b.append("<!-- END GENERATED ").append(LABEL).append(" -->\n");
        return b.toString();
    }

    private static void appendMaxSustainable(StringBuilder b, List<Level> levels, Slo slo) {
        OptionalInt best = maxSustainable(levels, slo);
        if (best.isPresent()) {
            Level l = levels.get(best.getAsInt());
            b.append(String.format(Locale.ROOT, "**Max sustainable rate: %d intents/s** (%.0f HTTP req/s, %.0f "
                    + "routing decisions/s), the highest level tested that meets the SLO along with every lower "
                    + "level. Route p50 / p99 / p999 there: %s / %s / %s ms.%n%n", l.offered(), l.requestsPerSecond(),
                    l.routesPerSecond(), ms(l.route().p50()), ms(l.route().p99()), ms(l.route().p999())));
            if (best.getAsInt() == levels.size() - 1) {
                b.append("Every level passed, so the real limit is above the top of this ladder.\n\n");
            }
        } else {
            b.append(String.format(Locale.ROOT, "**Max sustainable rate: none.** No level met the SLO (route p99 ≤ "
                    + "%d ms), not even the lowest.%n%n", slo.routeP99Micros() / 1000));
        }
    }

    static String csv(List<Level> levels, Slo slo) {
        StringBuilder b = new StringBuilder("level,offered_intents_per_s,hold_s,requests,errors,error_rate,"
                + "http_req_sent_per_s,routes_done_per_s,route_p50_ms,route_p99_ms,route_p999_ms,route_max_ms,outcome_p50_ms,"
                + "outcome_p99_ms,outcome_p999_ms,webhook_p50_ms,webhook_p99_ms,verdict,saturated\n");
        for (Level l : levels) {
            Verdict v = l.verdict(slo);
            if (v == Verdict.NOT_RUN) {
                b.append(String.format(Locale.ROOT, "%d,%d,%.0f,,,,,,,,,,,,,,,%s,%n", l.index(), l.offered(),
                        l.holdSeconds(), v));
                continue;
            }
            b.append(String.format(Locale.ROOT,
                    "%d,%d,%.0f,%d,%d,%.6f,%.1f,%.1f,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s%n",
                    l.index(), l.offered(), l.holdSeconds(), l.total().count(), l.total().errors(), l.errorRate(),
                    l.requestsPerSecond(), l.routesPerSecond(), ms(l.route().p50()), ms(l.route().p99()),
                    ms(l.route().p999()), ms(l.route().max()), ms(l.outcome().p50()), ms(l.outcome().p99()),
                    ms(l.outcome().p999()), ms(l.webhook().p50()), ms(l.webhook().p99()), v, l.saturated(slo)));
        }
        return b.toString();
    }

    /**
     * Replaces the marked section of {@code document}, or appends it if the markers are absent; text
     * outside the markers is kept byte for byte (same convention as the experiments' results writer).
     */
    static String replaceSection(String document, String label, String section) {
        String begin = "<!-- BEGIN GENERATED " + label + " -->";
        String end = "<!-- END GENERATED " + label + " -->";
        int from = document.indexOf(begin);
        int to = document.indexOf(end);
        if (from < 0 || to < 0) {
            if (from >= 0 || to >= 0) {
                throw new IllegalArgumentException("only one of the markers for " + label + " is present");
            }
            String sep = document.isEmpty() || document.endsWith("\n\n") ? "" : document.endsWith("\n") ? "\n" : "\n\n";
            return document + sep + section;
        }
        int after = to + end.length();
        if (after < document.length() && document.charAt(after) == '\n') {
            after++;
        }
        return document.substring(0, from) + section + document.substring(after);
    }

    /** Writes the section into {@code results} and the CSV to {@code csvFile}. */
    static void write(Path results, Path csvFile, String section, String csv) {
        try {
            String document = Files.exists(results) ? Files.readString(results, StandardCharsets.UTF_8) : "";
            Files.writeString(results, replaceSection(document, LABEL, section), StandardCharsets.UTF_8);
            Files.createDirectories(csvFile.toAbsolutePath().getParent());
            Files.writeString(csvFile, csv, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot write the load-test report", e);
        }
    }

    static String ms(long micros) {
        return String.format(Locale.ROOT, "%.2f", micros / 1000.0);
    }

    private static String pct(double fraction) {
        return String.format(Locale.ROOT, "%.2f", fraction * 100);
    }

    private static String seconds(long millis) {
        return millis % 1000 == 0 ? (millis / 1000) + " s" : String.format(Locale.ROOT, "%.1f s", millis / 1000.0);
    }
}
