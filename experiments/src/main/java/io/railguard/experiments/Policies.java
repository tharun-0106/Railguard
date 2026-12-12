package io.railguard.experiments;

import io.railguard.core.cascade.CascadeRules;
import io.railguard.core.health.CusumDetector;
import io.railguard.core.health.HealthDetector;
import io.railguard.core.health.HealthTransition;
import io.railguard.core.posterior.FractionalImputation;
import io.railguard.core.posterior.LambdaPenalty;
import io.railguard.core.posterior.ResolutionSurvival;
import io.railguard.core.resolution.BudgetedResolver;
import io.railguard.core.resolution.NaivePoller;
import io.railguard.core.resolution.ScheduleResolver;
import io.railguard.core.resolution.VoiAllocator;
import io.railguard.core.routing.ActionProbabilities;
import io.railguard.core.routing.CheckCostEstimator;
import io.railguard.core.routing.EliminatingPolicy;
import io.railguard.core.routing.RoutingPolicy;
import io.railguard.core.routing.SegmentPosterior;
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
import java.util.SplittableRandom;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

/**
 * The experiment's policies: a routing policy plus a resolver, named {@code <routing>+<resolver>}.
 * {@code all} is every baseline with the schedule resolver, plus Thompson sampling with the naive
 * poller as the reference that ignores NPCI limits. The pending-aware Thompson sampling variants
 * ({@code ts-pa}, and the {@code ts-lambda} ablation) are named explicitly. Any routing policy can be
 * wrapped in outage elimination (DESIGN §8.5) by adding {@code -elim} to its name, e.g.
 * {@code ts-elim+schedule}. The check allocators ({@code voi}, and the urgency-only ablation
 * {@code voi-u}) need Thompson-family routing and spend a budget matched to {@link #BUDGET_REFERENCE}
 * on the same (scenario, seed), optionally scaled: {@code ts-pa+voi@75}. Thompson-family routing
 * can add the feedback-cost term κ · ĉₚ (DESIGN §8.3) with {@code -k<κ>}, e.g. {@code ts-pa-k0.25}, and
 * any combination can cascade technical declines (DESIGN §8.6) with a third part,
 * {@code ts-pa+schedule+cascade}.
 */
public final class Policies {

    /** Thompson sampling with fractional imputation of unresolved attempts (DESIGN §8.2). */
    public static final String TS_PENDING_AWARE = "ts-pa";
    /** Ablation: Thompson sampling with λ failures per attempt unresolved after τ. */
    public static final String TS_LAMBDA = "ts-lambda";
    public static final List<String> ROUTING = List.of(StaticPriority.NAME, WeightedRoundRobin.NAME,
            SlidingWindowSuccessRate.NAME, ThompsonSampling.NAME, TS_PENDING_AWARE, TS_LAMBDA);
    public static final List<String> RESOLVERS = List.of(ScheduleResolver.NAME, NaivePoller.NAME, VoiAllocator.NAME,
            VoiAllocator.URGENCY_ONLY_NAME);
    /** Every budgeted run spends a share of what this policy spends on the same (scenario, seed). */
    public static final String BUDGET_REFERENCE = "ts+schedule";
    /** Routing policies a check allocator can read a posterior from. */
    static final List<String> THOMPSON_FAMILY = List.of(ThompsonSampling.NAME, TS_PENDING_AWARE, TS_LAMBDA);
    public static final List<String> ALL = List.of("static+schedule", "wrr+schedule", "swsr+schedule",
            "ts+schedule", "ts+naive");

    private Policies() {}

    /** Name suffix of a feedback-cost-aware routing policy: {@code -k<κ>}, e.g. {@code ts-pa-k0.25}. */
    public static final String KAPPA_SUFFIX = "-k";
    /** Optional third part of a policy name: technical declines cascade to an untried PSP (DESIGN §8.6). */
    public static final String CASCADE = "cascade";
    private static final Pattern KAPPA = Pattern.compile("(.+)-k(\\d+(?:\\.\\d+)?)");

    /**
     * One policy combination; {@code routing} may carry a feedback-cost suffix {@code -k<κ>} (Thompson
     * family only, DESIGN §8.3) and then the {@code -elim} suffix, and a check allocator ({@code voi},
     * {@code voi-u}) a budget suffix {@code @<percent>} of the reference spend (default 100, which is
     * dropped from the name). With {@code cascade}, a technical decline cascades to an untried PSP under
     * {@link CascadeRules#defaults()}; otherwise every intent gets one attempt.
     */
    public record Spec(String routing, String resolver, boolean cascade) {
        public Spec {
            String base = routing.endsWith(EliminatingPolicy.SUFFIX)
                    ? routing.substring(0, routing.length() - EliminatingPolicy.SUFFIX.length())
                    : routing;
            String family = base;
            Matcher k = KAPPA.matcher(base);
            if (k.matches()) {
                family = k.group(1);
                double kappa = Double.parseDouble(k.group(2));
                if (kappa > 100) {
                    throw new IllegalArgumentException("κ must be at most 100, was " + routing);
                }
                if (!THOMPSON_FAMILY.contains(family)) {
                    throw new IllegalArgumentException("the feedback-cost term " + KAPPA_SUFFIX + "<κ> needs "
                            + "Thompson-family routing, one of " + THOMPSON_FAMILY + "; was " + routing);
                }
            }
            if (!ROUTING.contains(family)) {
                throw new IllegalArgumentException("unknown routing policy " + routing + "; known: " + ROUTING
                        + ", Thompson family optionally with " + KAPPA_SUFFIX + "<κ>, each optionally with "
                        + EliminatingPolicy.SUFFIX);
            }
            int at = resolver.indexOf('@');
            String baseResolver = at < 0 ? resolver : resolver.substring(0, at);
            if (!RESOLVERS.contains(baseResolver)) {
                throw new IllegalArgumentException("unknown resolver " + resolver + "; known: " + RESOLVERS);
            }
            boolean allocates = baseResolver.equals(VoiAllocator.NAME)
                    || baseResolver.equals(VoiAllocator.URGENCY_ONLY_NAME);
            if (at >= 0) {
                if (!allocates) {
                    throw new IllegalArgumentException("only check allocators take a budget: " + resolver);
                }
                int percent = percent(resolver.substring(at + 1));
                resolver = percent == 100 ? baseResolver : baseResolver + "@" + percent;
            }
            if (allocates && !THOMPSON_FAMILY.contains(family)) {
                throw new IllegalArgumentException("the check allocator reads a Thompson posterior; routing must be "
                        + "one of " + THOMPSON_FAMILY + " (optionally " + EliminatingPolicy.SUFFIX + "), was " + routing);
            }
        }

        /** A combination with one attempt per intent (no cascade). */
        public Spec(String routing, String resolver) {
            this(routing, resolver, false);
        }

        private static int percent(String raw) {
            try {
                int v = Integer.parseInt(raw);
                if (v >= 1 && v <= 1_000) {
                    return v;
                }
            } catch (NumberFormatException e) {
                // fall through
            }
            throw new IllegalArgumentException("budget must be a whole percent in 1..1000, was @" + raw);
        }

        /** The resolver without the budget suffix. */
        public String baseResolver() {
            int at = resolver.indexOf('@');
            return at < 0 ? resolver : resolver.substring(0, at);
        }

        /** Whether a check allocator spends a budget matched to the reference (DESIGN §8.4). */
        public boolean budgeted() {
            return baseResolver().equals(VoiAllocator.NAME) || baseResolver().equals(VoiAllocator.URGENCY_ONLY_NAME);
        }

        /** The budget as a percent of the reference spend; 0 for unbudgeted resolvers. */
        public int budgetPercent() {
            if (!budgeted()) {
                return 0;
            }
            int at = resolver.indexOf('@');
            return at < 0 ? 100 : Integer.parseInt(resolver.substring(at + 1));
        }

        public String name() {
            return routing + "+" + resolver + (cascade ? "+" + CASCADE : "");
        }

        /** Whether routing is wrapped in outage elimination. */
        public boolean eliminates() {
            return routing.endsWith(EliminatingPolicy.SUFFIX);
        }

        /** The routing policy without the elimination suffix (κ suffix kept): the name its decisions carry. */
        public String baseRouting() {
            return eliminates() ? routing.substring(0, routing.length() - EliminatingPolicy.SUFFIX.length())
                    : routing;
        }

        /** The routing policy without the elimination and κ suffixes, e.g. {@code ts-pa}. */
        public String routingFamily() {
            Matcher k = KAPPA.matcher(baseRouting());
            return k.matches() ? k.group(1) : baseRouting();
        }

        /** Whether routing has the feedback-cost term (DESIGN §8.3), even with κ = 0. */
        public boolean feedbackCost() {
            return KAPPA.matcher(baseRouting()).matches();
        }

        /** κ of the feedback-cost term; 0 without one. */
        public double kappa() {
            Matcher k = KAPPA.matcher(baseRouting());
            return k.matches() ? Double.parseDouble(k.group(2)) : 0;
        }

        /** Whether it ignores NPCI limits (its R4/R5 violations are reported, not failures). */
        public boolean bypassesLimits() {
            return resolver.equals(NaivePoller.NAME);
        }
    }

    public static Spec parse(String name) {
        String[] parts = name.split("\\+", -1);
        if (parts.length == 3 && !parts[2].trim().equals(CASCADE)) {
            throw new IllegalArgumentException("the optional third part of a policy must be " + CASCADE + ", was "
                    + name);
        }
        if (parts.length != 2 && parts.length != 3) {
            throw new IllegalArgumentException("policy must be <routing>+<resolver>[+" + CASCADE + "], was " + name);
        }
        return new Spec(parts[0].trim(), parts[1].trim(), parts.length == 3);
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

    /** {@link #factory(Spec, RouterSetup, List, double, long, Consumer)} for an unbudgeted spec. */
    public static SimRouter.Factory factory(Spec spec, RouterSetup setup, List<CusumDetector.Config> detectors,
            double probeShare, Consumer<Instruments> created) {
        return factory(spec, setup, detectors, probeShare, -1, created);
    }

    /**
     * A simulator router factory for {@code spec} with one outage detector per entry of
     * {@code detectors}, each logging its transitions. If the spec eliminates, the first detector is the
     * one the elimination wrapper uses (with probe share {@code probeShare}); every other detector only
     * watches. A budgeted spec gets a {@link BudgetedResolver} earning {@code microCreditsPerIntent}
     * per routed intent, whose {@link VoiAllocator} reads the routing posterior and the first detector's
     * suspicion. Each router it creates is handed to {@code created} with its logs.
     */
    public static SimRouter.Factory factory(Spec spec, RouterSetup setup, List<CusumDetector.Config> detectors,
            double probeShare, long microCreditsPerIntent, Consumer<Instruments> created) {
        if ((spec.eliminates() || spec.budgeted()) && detectors.isEmpty()) {
            throw new IllegalArgumentException(spec.name() + " needs a detector configuration");
        }
        if (spec.budgeted() != (microCreditsPerIntent >= 0)) {
            throw new IllegalArgumentException(spec.name() + (spec.budgeted() ? " needs a check budget"
                    : " takes no check budget"));
        }
        List<CusumDetector.Config> configs = List.copyOf(detectors);
        return (pspIds, rngs) -> {
            if (!pspIds.equals(setup.psps())) {
                throw new IllegalArgumentException("world PSPs " + pspIds + " differ from setup " + setup.psps());
            }
            List<List<HealthTransition>> logs = new ArrayList<>();
            List<HealthDetector> shadows = new ArrayList<>();
            CheckCostEstimator costs = spec.feedbackCost()
                    ? new CheckCostEstimator(setup.psps(), setup.banks(), CheckCostEstimator.Config.defaults())
                    : null;
            RoutingPolicy policy = routing(spec, setup, rngs, costs);
            RoutingPolicy unwrapped = policy;
            CusumDetector first = null;
            for (int i = 0; i < configs.size(); i++) {
                List<HealthTransition> log = new ArrayList<>();
                logs.add(log);
                CusumDetector detector = new CusumDetector(setup.psps(), setup.banks(), configs.get(i), log::add);
                if (i == 0) {
                    first = detector;
                }
                if (i == 0 && spec.eliminates()) {
                    policy = new EliminatingPolicy(policy, detector, setup.psps(), probeShare,
                            rngs.stream("router/" + spec.routing() + "/probe"));
                } else {
                    shadows.add(detector);
                }
            }
            CusumDetector suspicion = first;
            CoreSimRouter router = new CoreSimRouter(policy, (client, scheduler) -> {
                if (spec.budgeted()) {
                    StatusCheckGate gate = new StatusCheckGate(setup.limits(), setup.gateBanks(), setup.peakHours(),
                            client, StatusCheckGate.Mode.ENFORCE);
                    VoiAllocator.Config config = spec.baseResolver().equals(VoiAllocator.NAME)
                            ? VoiAllocator.Config.defaults()
                            : VoiAllocator.Config.urgencyOnly();
                    VoiAllocator allocator = new VoiAllocator(config, (SegmentPosterior) unwrapped, suspicion,
                            setup.banks(), ResolutionSurvival.Config.defaults(), setup.limits().maxChecksPerAttempt(),
                            rngs.stream("router/" + spec.routing() + "/voi/relevance"));
                    return new CoreSimRouter.Resolution(new BudgetedResolver(gate, scheduler, allocator,
                            microCreditsPerIntent, BudgetedResolver.DEFAULT_TICK_MILLIS), gate);
                }
                if (spec.bypassesLimits()) {
                    StatusCheckGate gate = new StatusCheckGate(setup.limits(), setup.gateBanks(), setup.peakHours(),
                            client, StatusCheckGate.Mode.BYPASS);
                    return new CoreSimRouter.Resolution(NaivePoller.everyTenSeconds(gate, scheduler), gate);
                }
                StatusCheckGate gate = new StatusCheckGate(setup.limits(), setup.gateBanks(), setup.peakHours(),
                        client, StatusCheckGate.Mode.ENFORCE);
                return new CoreSimRouter.Resolution(new ScheduleResolver(gate, scheduler,
                        rngs.stream("router/schedule/jitter"), ScheduleResolver.Schedule.defaults()), gate);
            }, shadows, spec.cascade() ? new CoreSimRouter.Cascading(setup.psps(), CascadeRules.defaults()) : null,
                    costs);
            created.accept(new Instruments(router, logs));
            return router;
        };
    }

    /**
     * The routing policy of {@code spec}, without elimination. A feedback-cost variant ({@code -k<κ>})
     * draws from its family's random streams, so at κ = 0 it decides exactly like the family and every
     * κ of a sweep shares common random numbers.
     */
    /** Whether {@code spec}'s routing is stationary and can be an off-policy evaluation target. */
    public static boolean hasActionProbabilities(Spec spec) {
        String family = spec.routingFamily();
        return (family.equals(StaticPriority.NAME) || family.equals(WeightedRoundRobin.NAME))
                && !spec.eliminates() && !spec.cascade() && !spec.budgeted();
    }

    /**
     * The full action distribution of a stationary routing spec ({@code static}, {@code wrr}), built
     * exactly as {@link #routing} builds the policy for its runs. Reading it draws no random numbers;
     * the stream given to {@code wrr} is never used.
     */
    public static ActionProbabilities actionProbabilities(Spec spec, RouterSetup setup) {
        if (!hasActionProbabilities(spec)) {
            throw new IllegalArgumentException(spec.name() + " has no fixed action distribution: off-policy "
                    + "targets must be static or wrr routing without -elim, +cascade or a check budget");
        }
        return switch (spec.routingFamily()) {
            case StaticPriority.NAME -> new StaticPriority(setup.byFee());
            default -> new WeightedRoundRobin(setup.psps(), WeightedRoundRobin.inverseFeeWeights(setup.feesPaise()),
                    new SplittableRandom(0));
        };
    }

    static RoutingPolicy routing(Spec spec, RouterSetup setup, Rngs rngs, CheckCostEstimator costs) {
        String name = spec.baseRouting();
        double kappa = spec.kappa();
        return switch (spec.routingFamily()) {
            case StaticPriority.NAME -> new StaticPriority(setup.byFee());
            case WeightedRoundRobin.NAME -> new WeightedRoundRobin(setup.psps(),
                    WeightedRoundRobin.inverseFeeWeights(setup.feesPaise()), rngs.stream("router/wrr"));
            case SlidingWindowSuccessRate.NAME ->
                    SlidingWindowSuccessRate.withDefaults(setup.psps(), rngs.stream("router/swsr"));
            case ThompsonSampling.NAME -> new ThompsonSampling(setup.psps(), setup.banks(),
                    ThompsonSampling.Config.defaults(), name, null, costs, kappa, rngs.stream("router/ts/decision"),
                    rngs.stream("router/ts/explore"), rngs.stream("router/ts/propensity"));
            case TS_PENDING_AWARE -> {
                ThompsonSampling.Config ts = ThompsonSampling.Config.defaults();
                yield new ThompsonSampling(setup.psps(), setup.banks(), ts, name,
                        new FractionalImputation(setup.psps(), setup.banks(), ts.halfLifeMillis(),
                                FractionalImputation.Config.defaults()),
                        costs, kappa, rngs.stream("router/ts-pa/decision"), rngs.stream("router/ts-pa/explore"),
                        rngs.stream("router/ts-pa/propensity"));
            }
            case TS_LAMBDA -> {
                ThompsonSampling.Config ts = ThompsonSampling.Config.defaults();
                yield new ThompsonSampling(setup.psps(), setup.banks(), ts, name,
                        new LambdaPenalty(setup.psps(), setup.banks(), ts.halfLifeMillis(),
                                LambdaPenalty.Config.defaults()),
                        costs, kappa, rngs.stream("router/ts-lambda/decision"), rngs.stream("router/ts-lambda/explore"),
                        rngs.stream("router/ts-lambda/propensity"));
            }
            default -> throw new IllegalArgumentException("unknown routing policy " + spec.routing());
        };
    }
}
