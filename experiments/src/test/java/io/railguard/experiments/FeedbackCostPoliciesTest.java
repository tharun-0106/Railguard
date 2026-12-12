package io.railguard.experiments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.railguard.core.health.CusumDetector;
import io.railguard.sim.scenario.Scenario;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Policy names with the κ term and cascading, and what adding them must not change. */
class FeedbackCostPoliciesTest {

    static final DetectorSettings DETECTOR =
            new DetectorSettings(CusumDetector.Config.of(0.05, 8), DetectorSettings.PROBE_SHARE, "test");

    @Test
    void parsesKappaAndCascade() {
        Policies.Spec s = Policies.parse("ts-pa-k0.25-elim+schedule+cascade");
        assertThat(s.name()).isEqualTo("ts-pa-k0.25-elim+schedule+cascade");
        assertThat(s.cascade()).isTrue();
        assertThat(s.eliminates()).isTrue();
        assertThat(s.feedbackCost()).isTrue();
        assertThat(s.kappa()).isEqualTo(0.25);
        assertThat(s.baseRouting()).isEqualTo("ts-pa-k0.25");
        assertThat(s.routingFamily()).isEqualTo("ts-pa");

        Policies.Spec plain = Policies.parse("ts-pa+voi@75");
        assertThat(plain.cascade()).isFalse();
        assertThat(plain.feedbackCost()).isFalse();
        assertThat(plain.kappa()).isZero();
        assertThat(plain.routingFamily()).isEqualTo("ts-pa");
        assertThat(Policies.parse("ts-k0+schedule").feedbackCost()).isTrue();
        assertThat(Policies.parse("ts-lambda-k2+voi").budgeted()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"static-k0.5+schedule", "swsr-k1+schedule", "ts-k101+schedule", "ts-k-1+schedule",
        "ts-kx+schedule", "ts+schedule+retry", "ts+schedule+cascade+cascade", "ts-pa-elim-k1+schedule"})
    void rejectsBadNames(String name) {
        assertThatThrownBy(() -> Policies.parse(name)).isInstanceOf(IllegalArgumentException.class);
    }

    static Scenario holdout(String name, long intents) {
        return ExperimentRunner.select(ExperimentRunner.load(Path.of("..", "scenarios", "holdout"), intents),
                List.of(name)).getFirst();
    }

    @Test
    void kappaZeroRoutesExactlyLikeItsFamily() {
        Scenario surge = holdout("pending_surge", 10_000);
        RunSummary family = ExperimentRunner.runOne("holdout", surge, Policies.parse("ts-pa+schedule"), 2, DETECTOR,
                null).summary();
        RunSummary k0 = ExperimentRunner.runOne("holdout", surge, Policies.parse("ts-pa-k0+schedule"), 2, DETECTOR,
                null).summary();
        assertThat(k0.successes()).isEqualTo(family.successes());
        assertThat(k0.statusChecks()).isEqualTo(family.statusChecks());
        assertThat(k0.feesPaise()).isEqualTo(family.feesPaise());
        assertThat(k0.bucketSuccesses()).isEqualTo(family.bucketSuccesses());

        RunSummary k2 = ExperimentRunner.runOne("holdout", surge, Policies.parse("ts-pa-k2+schedule"), 2, DETECTOR,
                null).summary();
        assertThat(k2.feesPaise()).as("a large κ moves traffic").isNotEqualTo(family.feesPaise());
    }

    /**
     * Without κ or cascading, runs reproduce the committed results hashes of the allocator experiment
     * byte for byte (same scenario, seed, intents and detector).
     */
    @Test
    void existingPoliciesReproduceCommittedHashes() throws IOException {
        Path csv = Path.of("..", "docs", "results", "allocator-holdout-runs.csv");
        List<String> lines = Files.readAllLines(csv);
        List<String> header = List.of(lines.getFirst().split(","));
        int policy = header.indexOf("policy");
        int scenario = header.indexOf("scenario");
        int seed = header.indexOf("seed");
        int sha = header.indexOf("results_sha256");
        Map<String, String> committed = new HashMap<>();
        for (String line : lines.subList(1, lines.size())) {
            String[] f = line.split(",");
            if (f[seed].equals("1") && f[scenario].equals("pending_surge")) {
                committed.put(f[policy], f[sha]);
            }
        }
        DetectorSettings frozen = DetectorSettings.load(Path.of("..", "config", "detector.yaml"));
        ExperimentRunner.Config config = new ExperimentRunner.Config("holdout",
                Policies.parseList("ts+schedule,ts-pa+voi"), 1, 100_000, 2, Path.of("..", "scenarios"),
                List.of("pending_surge"), frozen);
        ExperimentRunner.Outcome outcome = ExperimentRunner.run(config,
                new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
        assertThat(outcome.failures()).isEmpty();
        assertThat(outcome.runs()).hasSize(2);
        for (RunSummary r : outcome.runs()) {
            assertThat(r.resultsSha256()).as(r.policy()).isEqualTo(committed.get(r.policy()));
        }
    }
}
