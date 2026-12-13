package io.railguard.loadtest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.railguard.loadtest.LatencyRecorder.Stats;
import io.railguard.loadtest.LatencyReport.Level;
import io.railguard.loadtest.LatencyReport.Slo;
import io.railguard.loadtest.LatencyReport.Verdict;
import java.time.Duration;
import java.util.List;
import java.util.OptionalInt;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.Test;

class LatencyReportTest {

    private static final Slo SLO = Slo.DEFAULT;

    private static Level level(int index, int offered, long routeP99Micros, long requests, long errors) {
        Stats route = new Stats(requests / 2, 0, 1_000, routeP99Micros, routeP99Micros * 2, routeP99Micros * 3);
        Stats outcome = new Stats(requests / 2, 0, 900, 4_000, 8_000, 9_000);
        return new Level(index, offered, 60, true, route, outcome, Stats.EMPTY, new Stats(requests, errors, 0, 0, 0, 0),
                requests / 2);
    }

    @ParameterizedTest(name = "p99 {0} µs, {2}/{1} errors -> {3}")
    @CsvSource({
            "50000, 10000, 10, PASS",
            "50001, 10000, 0, FAIL",
            "1000, 10000, 11, FAIL",
            "1000, 10000, 0, PASS"
    })
    void verdictAppliesBothLimits(long p99, long requests, long errors, Verdict expected) {
        assertThat(level(0, 100, p99, requests, errors).verdict(SLO)).isEqualTo(expected);
    }

    @Test
    void levelsWithoutRequestsOrAfterTheStopAreNotRun() {
        Level empty = new Level(0, 100, 60, true, Stats.EMPTY, Stats.EMPTY, Stats.EMPTY, Stats.EMPTY, 0);
        assertThat(empty.verdict(SLO)).isEqualTo(Verdict.NOT_RUN);
        Level stopped = new Level(1, 200, 60, false, Stats.EMPTY, Stats.EMPTY, Stats.EMPTY, Stats.EMPTY, 0);
        assertThat(stopped.verdict(SLO)).isEqualTo(Verdict.NOT_RUN);
    }

    @Test
    void maxSustainableNeedsEveryLowerLevelToPass() {
        List<Level> levels = List.of(level(0, 100, 5_000, 12_000, 0), level(1, 200, 9_000, 24_000, 0),
                level(2, 400, 80_000, 48_000, 0), level(3, 600, 9_000, 72_000, 0));
        assertThat(LatencyReport.maxSustainable(levels, SLO)).isEqualTo(OptionalInt.of(1));
        assertThat(LatencyReport.maxSustainable(List.of(level(0, 100, 90_000, 100, 0)), SLO)).isEmpty();
    }

    @Test
    void saturationIsErrorsOrFallingBehind() {
        assertThat(level(0, 100, 900_000, 12_000, 0).saturated(SLO)).isFalse(); // slow but keeping up
        assertThat(level(0, 100, 5_000, 12_000, 120).saturated(SLO)).isFalse(); // exactly 1% errors
        assertThat(level(0, 100, 5_000, 12_000, 121).saturated(SLO)).isTrue();
        assertThat(level(0, 100, 5_000, 11_400, 0).saturated(SLO)).isFalse(); // 95 OK routes/s
        assertThat(level(0, 100, 5_000, 11_000, 0).saturated(SLO)).isTrue(); // 91.7 OK routes/s
        // no errors yet, but the router finishes only 90 of the 100 routes/s offered: requests are queueing
        Level queueing = new Level(0, 100, 60, true, new Stats(6_000, 0, 3_000_000, 8_000_000, 8_100_000, 8_200_000),
                Stats.EMPTY, Stats.EMPTY, new Stats(12_000, 0, 0, 0, 0, 0), 5_400);
        assertThat(queueing.routesPerSecond()).isEqualTo(90.0);
        assertThat(queueing.saturated(SLO)).isTrue();
        assertThat(new Level(1, 200, 60, false, Stats.EMPTY, Stats.EMPTY, Stats.EMPTY, Stats.EMPTY, 0).saturated(SLO))
                .isFalse();
    }

    @Test
    void throughputLimitIsTheLastUnsaturatedLevelBeforeSaturation() {
        List<Level> levels = List.of(level(0, 100, 80_000, 12_000, 0), level(1, 200, 300_000, 24_000, 0),
                level(2, 400, 5_000, 48_000, 5_000), level(3, 600, 9_000, 72_000, 0));
        assertThat(LatencyReport.highestUnsaturated(levels, SLO)).isEqualTo(OptionalInt.of(1));
        assertThat(LatencyReport.maxSustainable(levels, SLO)).isEmpty();
        assertThat(LatencyReport.highestUnsaturated(List.of(level(0, 100, 1_000, 12_000, 1_000)), SLO)).isEmpty();
    }

    @Test
    void ratesComeFromTheHold() {
        Level l = level(0, 100, 5_000, 12_000, 6);
        assertThat(l.requestsPerSecond()).isEqualTo(200.0);
        assertThat(l.routesPerSecond()).isEqualTo(100.0);
        assertThat(l.errorRate()).isEqualTo(0.0005);
    }

    @Test
    void markdownShowsFailuresAndSkippedLevels() {
        LoadProfile profile = new LoadProfile(List.of(100, 200, 400), Duration.ofSeconds(30), Duration.ofSeconds(10),
                Duration.ofSeconds(60), Duration.ofSeconds(15));
        List<Level> levels = List.of(level(0, 100, 5_000, 12_000, 0), level(1, 200, 70_000, 24_000, 0),
                new Level(2, 400, 60, false, Stats.EMPTY, Stats.EMPTY, Stats.EMPTY, Stats.EMPTY, 0));
        LatencyReport.Setup setup = new LatencyReport.Setup("managed service", 42, "2026-12-13", "3.16.1",
                "16.4", "-Xmx1g", List.of(new MachineSpecs.Spec("CPU", "Test CPU")));
        String md = LatencyReport.markdown(levels, SLO, profile, setup);
        assertThat(md).startsWith("<!-- BEGIN GENERATED live-loadtest -->\n")
                .endsWith("<!-- END GENERATED live-loadtest -->\n")
                .contains("| 100 | 200 | 100 | 1.00 | 5.00 | 10.00 | 15.00 |")
                .contains("**fail**")
                .contains("| 400 | — |")
                .contains("not run")
                .contains("**Max sustainable rate: 100 intents/s**")
                .contains("- CPU: Test CPU")
                .contains("route p99 ≤ 50 ms");
        assertThat(md).contains("**Throughput limit: 200 intents/s**").contains("no level saturated");
        String csv = LatencyReport.csv(levels, SLO);
        assertThat(csv.lines()).hasSize(4);
        assertThat(csv.lines().toList().get(3)).endsWith("NOT_RUN,");
        assertThat(csv.lines().toList().get(2)).endsWith("FAIL,false").contains(",70.00,");
    }

    @Test
    void markdownWhenNothingMeetsTheSloAndTheRouterSaturates() {
        LoadProfile profile = new LoadProfile(List.of(10, 20), Duration.ofSeconds(30), Duration.ofSeconds(10),
                Duration.ofSeconds(60), Duration.ofSeconds(15));
        List<Level> levels = List.of(level(0, 10, 60_000, 1_200, 0), level(1, 20, 900_000, 2_400, 100));
        LatencyReport.Setup setup = new LatencyReport.Setup("managed service", 42, "2026-12-13", "3.16.1",
                "16.4", "-Xmx1g", List.of());
        String md = LatencyReport.markdown(levels, SLO, profile, setup);
        assertThat(md).contains("**Max sustainable rate: none.**")
                .contains("**Throughput limit: 10 intents/s**")
                .contains("the next level saturated")
                .contains("**fail**, saturated");
    }

    @Test
    void replaceSectionTouchesOnlyTheMarkedSection() {
        String doc = "# R\n\nhand\n\n<!-- BEGIN GENERATED live-loadtest -->\nold\n<!-- END GENERATED live-loadtest -->\n"
                + "\ntail\n";
        String section = "<!-- BEGIN GENERATED live-loadtest -->\nnew\n<!-- END GENERATED live-loadtest -->\n";
        assertThat(LatencyReport.replaceSection(doc, "live-loadtest", section))
                .isEqualTo("# R\n\nhand\n\n" + section + "\ntail\n");
        assertThat(LatencyReport.replaceSection("# R\n", "live-loadtest", section)).isEqualTo("# R\n\n" + section);
        assertThatThrownBy(() -> LatencyReport.replaceSection("<!-- BEGIN GENERATED live-loadtest -->", "live-loadtest",
                section)).isInstanceOf(IllegalArgumentException.class);
    }
}
