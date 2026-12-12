package io.railguard.experiments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.railguard.core.health.HealthDetector;
import io.railguard.core.health.HealthState;
import io.railguard.core.outcome.Outcome;
import io.railguard.core.payment.PaymentContext;
import io.railguard.core.payment.PaymentMethod;
import io.railguard.core.posterior.ResolutionSurvival.Kind;
import io.railguard.core.resolution.PendingAttempt;
import io.railguard.core.resolution.PendingResolver;
import io.railguard.core.routing.Decision;
import io.railguard.core.routing.ObservedOutcome;
import io.railguard.core.routing.RoutingPolicy;
import io.railguard.core.status.PeakHours;
import io.railguard.core.status.StatusCheckGate;
import io.railguard.core.status.StatusCheckLimits;
import io.railguard.core.status.StatusCheckResult;
import io.railguard.experiments.sim.CoreSimRouter;
import io.railguard.sim.world.Observation;
import io.railguard.sim.world.RouterActions;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Check allocators in the experiments: policy names, wiring, the equal-budget protocol and the report. */
class AllocatorExperimentTest {

    static final Path SCENARIOS = Path.of("..", "scenarios");
    static final List<String> SMALL = List.of("pending_surge", AllocatorReport.REPLAY);

    static ExperimentRunner.Outcome outcome;
    static DetectorSettings detector;

    @BeforeAll
    static void smallBudgetedRun() {
        detector = DetectorSettings.load(Path.of("..", "config", "detector.yaml"));
        ExperimentRunner.Config config = new ExperimentRunner.Config("holdout",
                Policies.parseList("ts+schedule,ts+voi,ts-pa+voi,ts-pa+voi-u,ts-pa+voi@50"), 2, 15_000, 4, SCENARIOS,
                SMALL, detector);
        outcome = ExperimentRunner.run(config, new PrintStream(new ByteArrayOutputStream(), true,
                StandardCharsets.UTF_8));
    }

    // --- policy names ---

    @Test
    void allocatorPoliciesParseWithAnOptionalBudget() {
        Policies.Spec voi = Policies.parse("ts-pa+voi");
        assertThat(voi.budgeted()).isTrue();
        assertThat(voi.budgetPercent()).isEqualTo(100);
        assertThat(Policies.parse("ts-pa+voi@100").name()).isEqualTo("ts-pa+voi");
        Policies.Spec low = Policies.parse("ts-elim+voi-u@75");
        assertThat(low.name()).isEqualTo("ts-elim+voi-u@75");
        assertThat(low.baseResolver()).isEqualTo("voi-u");
        assertThat(low.budgetPercent()).isEqualTo(75);
        Policies.Spec schedule = Policies.parse("ts+schedule");
        assertThat(schedule.budgeted()).isFalse();
        assertThat(schedule.budgetPercent()).isZero();
    }

    @Test
    void allocatorsNeedThompsonRoutingAndAWholePercent() {
        for (String bad : List.of("static+voi", "swsr-elim+voi-u", "ts+schedule@50", "ts+voi@0", "ts+voi@x",
                "ts+voi@1001", "ts+voi@")) {
            assertThatThrownBy(() -> Policies.parse(bad)).as(bad).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void factoryInsistsOnABudgetForAllocatorsOnly() {
        var scenario = ExperimentRunner.load(SCENARIOS.resolve("holdout"), 1_000).getFirst();
        Policies.RouterSetup setup = Policies.RouterSetup.of(scenario);
        List<io.railguard.core.health.CusumDetector.Config> det = List.of(detector.detector());
        assertThatThrownBy(() -> Policies.factory(Policies.parse("ts+voi"), setup, det, 0.05, r -> {}))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Policies.factory(Policies.parse("ts+schedule"), setup, det, 0.05, 10, r -> {}))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Policies.factory(Policies.parse("ts+voi"), setup, List.of(), 0.05, 10, r -> {}))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // --- wiring: a check result reaches the policy, the detectors and the resolver in one event ---

    @Test
    void aCheckResultReachesPolicyDetectorAndResolverInTheSameEvent() {
        List<String> events = new ArrayList<>();
        RoutingPolicy policy = new RoutingPolicy() {
            @Override
            public String name() {
                return "stub";
            }

            @Override
            public Decision route(PaymentContext context, long nowMillis) {
                events.add("route@" + nowMillis);
                return new Decision("stub", List.of(new Decision.Candidate("psp-a", 1)), "psp-a", 1, "only");
            }

            @Override
            public Decision route(PaymentContext context, long nowMillis, Set<String> eligible) {
                return route(context, nowMillis);
            }

            @Override
            public void observe(ObservedOutcome outcome) {
                events.add("policy:" + outcome.source() + ":" + outcome.outcome().kind() + "@" + outcome.timeMillis());
            }
        };
        HealthDetector shadow = new HealthDetector() {
            @Override
            public void observe(ObservedOutcome outcome) {
                events.add("detector:" + outcome.source() + "@" + outcome.timeMillis());
            }

            @Override
            public HealthState state(String psp, String bank) {
                return HealthState.HEALTHY;
            }

            @Override
            public boolean probeable(String psp, String bank, long nowMillis) {
                return true;
            }

            @Override
            public double suspicion(String psp, String bank) {
                return 0;
            }
        };
        PendingResolver resolver = new PendingResolver() {
            @Override
            public String name() {
                return "recording";
            }

            @Override
            public void onRouted(long nowMillis) {
                events.add("resolver:routed@" + nowMillis);
            }

            @Override
            public void onIndeterminate(PendingAttempt attempt, long nowMillis) {
                events.add("resolver:open:" + attempt.method() + ":" + attempt.kind() + "@" + nowMillis);
            }

            @Override
            public void onResolved(long attemptId, Outcome outcome, long nowMillis) {
                events.add("resolver:resolved:" + outcome.kind() + "@" + nowMillis);
            }
        };
        CoreSimRouter router = new CoreSimRouter(policy, (client, scheduler) -> new CoreSimRouter.Resolution(resolver,
                new StatusCheckGate(new StatusCheckLimits(90_000, 3, 7_200_000, 0.5, 2, 0.25),
                        List.of(new StatusCheckGate.Bank("bank-a", 10)), PeakHours.none(), client,
                        StatusCheckGate.Mode.ENFORCE)), List.of(shadow));
        RouterActions actions = new RouterActions() {
            @Override
            public long now() {
                return 0;
            }

            @Override
            public void retry(long intentId) {}

            @Override
            public void statusCheck(long attemptId, boolean customerInitiated) {}

            @Override
            public void at(long timeMillis, Consumer<RouterActions> action) {}
        };

        router.route(new PaymentContext(7, PaymentMethod.UPI_INTENT, 10_000, 0, "bank-a", 12), 1_000);
        router.onObservation(new Observation(2_000, Observation.Source.RESPONSE, 70, 7, 1, "psp-a", "bank-a",
                PaymentMethod.UPI_INTENT, Outcome.PENDING, null), actions);
        router.onObservation(new Observation(95_000, Observation.Source.STATUS_CHECK, 70, 7, 1, "psp-a", "bank-a",
                PaymentMethod.UPI_INTENT, Outcome.SUCCESS, new StatusCheckResult.Resolved(Outcome.SUCCESS)), actions);
        // a webhook after the check resolved it is ignored by everyone
        router.onObservation(new Observation(96_000, Observation.Source.WEBHOOK, 70, 7, 1, "psp-a", "bank-a",
                PaymentMethod.UPI_INTENT, Outcome.SUCCESS, null), actions);

        assertThat(events).containsExactly(
                "resolver:routed@1000", "route@1000",
                "policy:RESPONSE:PENDING@2000", "detector:RESPONSE@2000",
                "resolver:open:UPI_INTENT:" + Kind.PENDING + "@2000",
                "policy:STATUS_CHECK:SUCCESS@95000", "detector:STATUS_CHECK@95000", "resolver:resolved:SUCCESS@95000");
    }

    // --- equal-budget protocol ---

    @Test
    void budgetedRunsAreCleanAndSpendTheirBudgetWithinOnePercent() {
        assertThat(outcome.failures()).isEmpty();
        List<RunSummary> budgeted = outcome.runs().stream().filter(r -> !Double.isNaN(r.budgetChecks())).toList();
        assertThat(budgeted).hasSize(SMALL.size() * 4 * 2);
        for (RunSummary r : budgeted) {
            RunSummary ref = reference(r);
            double percent = Policies.parse(r.policy()).budgetPercent();
            assertThat(r.budgetChecks()).isEqualTo(ref.statusChecks() * percent / 100.0);
            assertThat(r.intents()).isEqualTo(ref.intents());
            assertThat(r.withinBudget(ExperimentRunner.BUDGET_TOLERANCE)).as(r.policy() + " " + r.scenario()).isTrue();
            assertThat(r.statusChecks()).isLessThanOrEqualTo((long) Math.floor(r.budgetChecks()));
            assertThat(r.npciViolations()).isZero();
            assertThat(r.otherViolations()).isZero();
            assertThat(r.gateDeferrals()).isZero();
        }
    }

    @Test
    void budgetedRunsAreDeterministic() {
        Policies.Spec spec = Policies.parse("ts-pa+voi");
        var scenario = ExperimentRunner.select(ExperimentRunner.load(SCENARIOS.resolve("holdout"), 15_000),
                List.of("pending_surge")).getFirst();
        RunSummary ref = reference(outcome.runs().stream()
                .filter(r -> r.policy().equals("ts-pa+voi") && r.scenario().equals("pending_surge") && r.seed() == 2)
                .findFirst().orElseThrow());
        RunSummary again = ExperimentRunner.runOne("holdout", scenario, spec, 2, detector,
                ExperimentRunner.Budget.of(ref, 100)).summary();
        RunSummary first = outcome.runs().stream()
                .filter(r -> r.policy().equals("ts-pa+voi") && r.scenario().equals("pending_surge") && r.seed() == 2)
                .findFirst().orElseThrow();
        assertThat(again.resultsSha256()).isEqualTo(first.resultsSha256());
    }

    @Test
    void aMissedBudgetFailsTheExperiment() {
        List<RunSummary> runs = new ArrayList<>(outcome.runs());
        RunSummary voi = runs.stream().filter(r -> r.policy().equals("ts+voi")).findFirst().orElseThrow();
        runs.set(runs.indexOf(voi), withBudget(voi, voi.statusChecks() * 1.05));
        assertThat(ExperimentRunner.budgetFailures(runs, "holdout")).singleElement().asString()
                .contains("equal-budget check failed").contains("ts+voi");
        assertThat(ExperimentRunner.budgetFailures(outcome.runs(), "holdout")).isEmpty();
    }

    @Test
    void allocatorsWithoutTheReferenceAreRefused() {
        ExperimentRunner.Config config = new ExperimentRunner.Config("holdout", Policies.parseList("ts+voi"), 1, 5_000,
                1, SCENARIOS, List.of("pending_surge"), detector);
        assertThatThrownBy(() -> ExperimentRunner.run(config, new PrintStream(new ByteArrayOutputStream(), true,
                StandardCharsets.UTF_8))).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(Policies.BUDGET_REFERENCE);
    }

    // --- report ---

    @Test
    void reportHasTheEqualBudgetCheckAndAResultPerHypothesis(@TempDir Path out) throws Exception {
        List<Policies.Spec> policies = Policies.parseList("ts+schedule,ts+voi,ts-pa+voi,ts-pa+voi-u,ts-pa+voi@50");
        String md = ResultsWriter.markdown("allocator-holdout", "VOI", "cmd", "holdout", outcome.scenarios(), policies,
                outcome.runs(), 2, "charts", detector);
        assertThat(md).contains("### Equal-budget check", "### H1: detection delay at equal budget",
                "### H2: incident-window success at equal budget", "### H3: limits, peak load and resolution speed",
                "### Budget curve", "allocator-holdout-budget-curve.png", "headline-holdout-pending_surge.png",
                "yes, every run", "Δ `ts-pa+voi`");
        assertThat(md).doesNotContain("**no:");

        AllocatorReport.charts(out, "allocator-holdout", "holdout", outcome.scenarios(), policies, outcome.runs(), 2);
        assertThat(out.resolve("allocator-holdout-budget-curve.png")).isNotEmptyFile();
        assertThat(out.resolve(Charts.headlineFileName("holdout", "pending_surge"))).isNotEmptyFile();
        assertThat(out.resolve(Charts.headlineFileName("holdout", AllocatorReport.REPLAY))).isNotEmptyFile();
        assertThat(Files.list(out).count()).isEqualTo(3);
    }

    @Test
    void curvesGroupBudgetsOfOneAllocatorInOrder() {
        var curves = AllocatorReport.curves(Policies.parseList("ts+schedule,ts-pa+voi@125,ts-pa+voi,ts+voi,ts-pa+voi@50"));
        assertThat(curves).containsOnlyKeys("ts-pa+voi");
        assertThat(curves.get("ts-pa+voi")).extracting(Policies.Spec::budgetPercent).containsExactly(50, 100, 125);
    }

    private static RunSummary reference(RunSummary r) {
        return outcome.runs().stream().filter(x -> x.policy().equals(Policies.BUDGET_REFERENCE)
                && x.scenario().equals(r.scenario()) && x.seed() == r.seed()).findFirst().orElseThrow();
    }

    private static RunSummary withBudget(RunSummary r, double budget) {
        return new RunSummary(r.set(), r.scenario(), r.policy(), r.seed(), r.bypassesLimits(), r.intents(),
                r.successes(), r.incidentIntents(), r.incidentSuccesses(), r.gmvPaise(), r.statusChecks(),
                r.indeterminate(), r.peakCallsPerSecond(), r.statusApiRefused(), r.ttrEligible(), r.ttrP50Ms(),
                r.ttrP90Ms(), r.resolvedWithin10Min(), r.npciViolations(), r.otherViolations(), r.gateDeferrals(),
                r.resultsSha256(), r.bucketIntents(), r.bucketSuccesses(), r.detection(), budget,
                r.attempts(), r.cascadedIntents(), r.feesPaise());
    }
}
