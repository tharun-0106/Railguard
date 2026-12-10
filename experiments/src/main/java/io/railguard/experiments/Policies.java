package io.railguard.experiments;

import io.railguard.core.health.CusumDetector;
import io.railguard.core.health.HealthDetector;
import io.railguard.core.health.HealthTransition;
import io.railguard.core.posterior.FractionalImputation;
import io.railguard.core.posterior.LambdaPenalty;
import io.railguard.core.resolution.NaivePoller;
import io.railguard.core.resolution.ScheduleResolver;
import io.railguard.core.routing.EliminatingPolicy;
import io.railguard.core.routing.RoutingPolicy;
import io.railguard.core.routing.SlidingWindowSuccessRate;
import io.railguard.core.routing.StaticPriority;
import io.railguard.core.routing.ThompsonSampling;
import io.railguard.core.routing.WeightedRoundRobin;
import io.railguard.core.status.PeakHours;
import io.railguard.core.status.StatusCheckGate;
import io.railguard.core.status.StatusCheckLimits;
import io.railguard.experiments.sim.CoreSimRouter;
import io.railguard.sim.engine.Rngs;
import io.railguard.sim.scenario.Scenario;
import io.railguard.sim.world.SimRouter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.stream.IntStream;

/**
 * The experiment's policies: a routing policy plus a resolver, named {@code <routing>+<resolver>}.
 * {@code all} is every baseline with the schedule resolver, plus Thompson sampling with the naive
 * poller as the reference that ignores NPCI limits. The pending-aware Thompson sampling variants
 * ({@code ts-pa}, and the {@code ts-lambda} ablation) are named explicitly. Any routing policy can be
 * wrapped in outage elimination (DESIGN §8.5) by adding {@code -elim} to its name, e.g.
 * {@code ts-elim+schedule}.
 */
public final class Policies {

    /** Thompson sampling with fractional imputation of unresolved attempts (DESIGN §8.2). */
    public static final String TS_PENDING_AWARE = "ts-pa";
    /** Ablation: Thompson sampling with λ failures per attempt unresolved after τ. */
    public static final String TS_LAMBDA = "ts-lambda";
    public static final List<String> ROUTING = List.of(StaticPriority.NAME, WeightedRoundRobin.NAME,
            SlidingWindowSuccessRate.NAME, ThompsonSampling.NAME, TS_PENDING_AWARE, TS_LAMBDA);
    public static final List<String> RESOLVERS = List.of(ScheduleResolver.NAME, NaivePoller.NAME);
    public static final List<String> ALL = List.of("static+schedule", "wrr+schedule", "swsr+schedule",
            "ts+schedule", "ts+naive");

    private Policies() {}

    /** One policy combination; {@code routing} may carry the {@code -elim} suffix. */
    public record Spec(String routing, String resolver) {
        public Spec {
            String base = routing.endsWith(EliminatingPolicy.SUFFIX)
                    ? routing.substring(0, routing.length() - EliminatingPolicy.SUFFIX.length())
                    : routing;
            if (!ROUTING.contains(base)) {
                throw new IllegalArgumentException("unknown routing policy " + routing + "; known: " + ROUTING
                        + ", each optionally with " + EliminatingPolicy.SUFFIX);
            }
            if (!RESOLVERS.contains(resolver)) {
                throw new IllegalArgumentException("unknown resolver " + resolver + "; known: " + RESOLVERS);
            }
        }

        public String name() {
            return routing + "+" + resolver;
        }

        /** Whether routing is wrapped in outage elimination. */
        public boolean eliminates() {
            return routing.endsWith(EliminatingPolicy.SUFFIX);
        }

        /** The routing policy without the elimination suffix. */
        public String baseRouting() {
            return eliminates() ? routing.substring(0, routing.length() - EliminatingPolicy.SUFFIX.length())
                    : routing;
        }

        /** Whether it ignores NPCI limits (its R4/R5 violations are reported, not failures). */
        public boolean bypassesLimits() {
            return resolver.equals(NaivePoller.NAME);
        }
    }

    public static Spec parse(String name) {
        String[] parts = name.split("\\+", -1);
        if (parts.length != 2) {
            throw new IllegalArgumentException("policy must be <routing>+<resolver>, was " + name);
        }
        return new Spec(parts[0].trim(), parts[1].trim());
    }

    /** {@code all}, or a comma-separated list of {@code <routing>+<resolver>}; duplicates dropped, order kept. */
    public static List<Spec> parseList(String list) {
        List<String> names = list.equals("all") ? ALL : List.of(list.split(","));
        List<Spec> specs = new ArrayList<>();
        for (String n : new LinkedHashSet<>(names.stream().map(String::trim).toList())) {
            specs.add(parse(n));
        }
        if (specs.isEmpty()) {
            throw new IllegalArgumentException("no policies given");
        }
        return specs;
    }

    /**
     * What a router may know about the world: the PSPs and their contracted fees, the payer banks and
     * their agreed status-API capacities, the NPCI limits and peak hours. No incident, outcome model or
     * ground truth.
     */
    public record RouterSetup(List<String> psps, long[] feesPaise, List<String> banks,
            List<StatusCheckGate.Bank> gateBanks, StatusCheckLimits limits, PeakHours peakHours) {
        public RouterSetup {
            psps = List.copyOf(psps);
            feesPaise = feesPaise.clone();
            banks = List.copyOf(banks);
            gateBanks = List.copyOf(gateBanks);
            Objects.requireNonNull(limits, "limits");
            Objects.requireNonNull(peakHours, "peakHours");
        }

        public static RouterSetup of(Scenario s) {
            List<StatusCheckGate.Bank> gateBanks = s.banks().stream()
                    .map(b -> new StatusCheckGate.Bank(b.id(), b.statusApiCapacityPerSecond())).toList();
            List<PeakHours.Window> windows = s.peakWindows().stream()
                    .map(w -> new PeakHours.Window(w.fromMinute(), w.toMinute())).toList();
            return new RouterSetup(s.psps().stream().map(Scenario.PspSpec::id).toList(),
                    s.psps().stream().mapToLong(Scenario.PspSpec::feePaise).toArray(),
                    s.banks().stream().map(Scenario.BankSpec::id).toList(), gateBanks, s.statusCheckLimits(),
                    new PeakHours(s.startTime().getOffset().getTotalSeconds(), windows));
        }

        /** PSP ids by fee, cheapest first (ties keep scenario order). */
        public List<String> byFee() {
            return IntStream.range(0, psps.size()).boxed()
                    .sorted(Comparator.comparingLong((Integer i) -> feesPaise[i]).thenComparingInt(i -> i))
                    .map(psps::get).toList();
        }
    }

    /** A run's router and the transition log of each of its outage detectors, in the order configured. */
    public record Instruments(CoreSimRouter router, List<List<HealthTransition>> health) {
        public Instruments {
            Objects.requireNonNull(router, "router");
            health = List.copyOf(health);
        }
    }

    /**
     * A simulator router factory for {@code spec} with one outage detector per entry of
     * {@code detectors}, each logging its transitions. If the spec eliminates, the first detector is the
     * one the elimination wrapper uses (with probe share {@code probeShare}); every other detector only
     * watches. Each router it creates is handed to {@code created} with its logs.
     */
    public static SimRouter.Factory factory(Spec spec, RouterSetup setup, List<CusumDetector.Config> detectors,
            double probeShare, Consumer<Instruments> created) {
        if (spec.eliminates() && detectors.isEmpty()) {
            throw new IllegalArgumentException(spec.name() + " needs a detector configuration");
        }
        List<CusumDetector.Config> configs = List.copyOf(detectors);
        return (pspIds, rngs) -> {
            if (!pspIds.equals(setup.psps())) {
                throw new IllegalArgumentException("world PSPs " + pspIds + " differ from setup " + setup.psps());
            }
            List<List<HealthTransition>> logs = new ArrayList<>();
            List<HealthDetector> shadows = new ArrayList<>();
            RoutingPolicy policy = routing(spec.baseRouting(), setup, rngs);
            for (int i = 0; i < configs.size(); i++) {
                List<HealthTransition> log = new ArrayList<>();
                logs.add(log);
                CusumDetector detector = new CusumDetector(setup.psps(), setup.banks(), configs.get(i), log::add);
                if (i == 0 && spec.eliminates()) {
                    policy = new EliminatingPolicy(policy, detector, setup.psps(), probeShare,
                            rngs.stream("router/" + spec.routing() + "/probe"));
                } else {
                    shadows.add(detector);
                }
            }
            CoreSimRouter router = new CoreSimRouter(policy, (client, scheduler) -> {
                if (spec.bypassesLimits()) {
                    StatusCheckGate gate = new StatusCheckGate(setup.limits(), setup.gateBanks(), setup.peakHours(),
                            client, StatusCheckGate.Mode.BYPASS);
                    return new CoreSimRouter.Resolution(NaivePoller.everyTenSeconds(gate, scheduler), gate);
                }
                StatusCheckGate gate = new StatusCheckGate(setup.limits(), setup.gateBanks(), setup.peakHours(),
                        client, StatusCheckGate.Mode.ENFORCE);
                return new CoreSimRouter.Resolution(new ScheduleResolver(gate, scheduler,
                        rngs.stream("router/schedule/jitter"), ScheduleResolver.Schedule.defaults()), gate);
            }, shadows);
            created.accept(new Instruments(router, logs));
            return router;
        };
    }

    static RoutingPolicy routing(String name, RouterSetup setup, Rngs rngs) {
        return switch (name) {
            case StaticPriority.NAME -> new StaticPriority(setup.byFee());
            case WeightedRoundRobin.NAME -> new WeightedRoundRobin(setup.psps(),
                    WeightedRoundRobin.inverseFeeWeights(setup.feesPaise()), rngs.stream("router/wrr"));
            case SlidingWindowSuccessRate.NAME ->
                    SlidingWindowSuccessRate.withDefaults(setup.psps(), rngs.stream("router/swsr"));
            case ThompsonSampling.NAME -> new ThompsonSampling(setup.psps(), setup.banks(),
                    ThompsonSampling.Config.defaults(), rngs.stream("router/ts/decision"),
                    rngs.stream("router/ts/explore"), rngs.stream("router/ts/propensity"));
            case TS_PENDING_AWARE -> {
                ThompsonSampling.Config ts = ThompsonSampling.Config.defaults();
                yield new ThompsonSampling(setup.psps(), setup.banks(), ts, TS_PENDING_AWARE,
                        new FractionalImputation(setup.psps(), setup.banks(), ts.halfLifeMillis(),
                                FractionalImputation.Config.defaults()),
                        rngs.stream("router/ts-pa/decision"), rngs.stream("router/ts-pa/explore"),
                        rngs.stream("router/ts-pa/propensity"));
            }
            case TS_LAMBDA -> {
                ThompsonSampling.Config ts = ThompsonSampling.Config.defaults();
                yield new ThompsonSampling(setup.psps(), setup.banks(), ts, TS_LAMBDA,
                        new LambdaPenalty(setup.psps(), setup.banks(), ts.halfLifeMillis(),
                                LambdaPenalty.Config.defaults()),
                        rngs.stream("router/ts-lambda/decision"), rngs.stream("router/ts-lambda/explore"),
                        rngs.stream("router/ts-lambda/propensity"));
            }
            default -> throw new IllegalArgumentException("unknown routing policy " + name);
        };
    }
}
