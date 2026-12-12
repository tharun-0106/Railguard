package io.railguard.experiments.sim;

import io.railguard.core.cascade.CascadeRules;
import io.railguard.core.cascade.IntentCascade;
import io.railguard.core.health.HealthDetector;
import io.railguard.core.payment.PaymentContext;
import io.railguard.core.posterior.ResolutionSurvival;
import io.railguard.core.resolution.PendingAttempt;
import io.railguard.core.resolution.PendingResolver;
import io.railguard.core.routing.CheckCostEstimator;
import io.railguard.core.routing.Decision;
import io.railguard.core.routing.ObservedOutcome;
import io.railguard.core.routing.RoutingPolicy;
import io.railguard.core.status.StatusApiClient;
import io.railguard.core.status.StatusCheckGate;
import io.railguard.core.time.Scheduler;
import io.railguard.sim.world.Observation;
import io.railguard.sim.world.RouterActions;
import io.railguard.sim.world.SimRouter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Runs router-core components in the simulator: a {@link RoutingPolicy} chooses PSPs, a
 * {@link PendingResolver} spends status checks on indeterminate attempts, and every check goes through
 * the resolver's {@link StatusCheckGate}. The router sees only payment contexts and observations.
 *
 * <p>It delivers each attempt's first final outcome exactly once, in one event: to the policy, then
 * the outage detectors, then the resolver (a webhook arriving after a status check already resolved
 * the attempt is ignored). The resolver also hears of every routed intent (first attempts only), which
 * earns a budgeted resolver its check credit. Shadow outage detectors, if any, receive exactly what the
 * policy receives, after it; they only watch (detection metrics, threshold tuning) and never affect
 * routing.
 *
 * <p><b>Cascade</b> (DESIGN §8.6). Without {@link Cascading}, every intent gets one attempt. With it,
 * each intent runs an {@link IntentCascade}: after a technical decline the rules allow, the router
 * asks the world for the next attempt, which the policy routes among the untried PSPs only (its
 * propensity is the restricted one). Business declines and indeterminate attempts never cascade: the
 * state machine refuses. A {@link CheckCostEstimator}, if given, hears of every status check sent to
 * the status API. Not thread-safe; one per run.
 */
public final class CoreSimRouter implements SimRouter, Scheduler, StatusApiClient {

    /** Builds the resolution side for a run, given the router's status-API client and scheduler. */
    @FunctionalInterface
    public interface ResolutionFactory {
        Resolution create(StatusApiClient client, Scheduler scheduler);
    }

    /** A resolver and the gate it checks through. */
    public record Resolution(PendingResolver resolver, StatusCheckGate gate) {
        public Resolution {
            Objects.requireNonNull(resolver, "resolver");
            Objects.requireNonNull(gate, "gate");
        }
    }

    /** Cascade technical declines among {@code psps} under {@code rules}. */
    public record Cascading(List<String> psps, CascadeRules rules) {
        public Cascading {
            psps = List.copyOf(psps);
            Objects.requireNonNull(rules, "rules");
        }
    }

    private final RoutingPolicy policy;
    private final Resolution resolution;
    private final List<HealthDetector> shadows;
    private final Cascading cascading; // null: one attempt per intent
    private final CheckCostEstimator costs; // null: nobody counts checks
    private RouterActions actions;
    // When each intent's current attempt was routed, until its response arrives. Lookup only.
    private final Map<Long, Long> routedAt = new HashMap<>();
    // Indeterminate attempts whose final outcome the router has not learned yet, with their PSP. Lookup only.
    private final Map<Long, String> open = new HashMap<>();
    // Cascade state of every intent that has not ended. Lookup only.
    private final Map<Long, IntentCascade> intents = new HashMap<>();

    public CoreSimRouter(RoutingPolicy policy, ResolutionFactory resolution) {
        this(policy, resolution, List.of());
    }

    /** @param shadows detectors fed every observation the policy gets; they do not route */
    public CoreSimRouter(RoutingPolicy policy, ResolutionFactory resolution, List<HealthDetector> shadows) {
        this(policy, resolution, shadows, null, null);
    }

    /**
     * @param cascading how technical declines cascade; null for one attempt per intent
     * @param costs     told of every status check sent; null if no policy estimates check costs
     */
    public CoreSimRouter(RoutingPolicy policy, ResolutionFactory resolution, List<HealthDetector> shadows,
            Cascading cascading, CheckCostEstimator costs) {
        this.policy = Objects.requireNonNull(policy, "policy");
        this.shadows = List.copyOf(shadows);
        this.cascading = cascading;
        this.costs = costs;
        this.resolution = Objects.requireNonNull(resolution.create(this, this), "resolution");
    }

    public RoutingPolicy policy() {
        return policy;
    }

    public StatusCheckGate gate() {
        return resolution.gate();
    }

    public PendingResolver resolver() {
        return resolution.resolver();
    }

    @Override
    public Decision route(PaymentContext context, long nowMillis) {
        long intentId = context.intentId();
        if (routedAt.put(intentId, nowMillis) != null) {
            throw new IllegalStateException("intent " + intentId + " routed while its attempt is in flight");
        }
        if (cascading == null) {
            // a later attempt's response is refused in onObservation: this router does not cascade
            resolution.resolver().onRouted(nowMillis);
            return policy.route(context, nowMillis);
        }
        IntentCascade cascade = intents.get(intentId);
        Decision decision;
        if (cascade == null) {
            cascade = new IntentCascade(intentId, cascading.psps(), cascading.rules());
            intents.put(intentId, cascade);
            resolution.resolver().onRouted(nowMillis);
            decision = policy.route(context, nowMillis);
        } else {
            // throws unless the previous attempt was a technical decline the rules let cascade
            decision = policy.route(context, nowMillis, cascade.eligible());
        }
        cascade.begin(decision.chosenPsp(), nowMillis);
        return decision;
    }

    @Override
    public void onObservation(Observation o, RouterActions routerActions) {
        this.actions = routerActions;
        ObservedOutcome seen = new ObservedOutcome(o.timeMillis(), source(o.source()), o.attemptId(), o.intentId(),
                o.psp(), o.bank(), o.method(), o.outcome());
        if (o.source() == Observation.Source.RESPONSE) {
            Long created = cascading != null || o.attemptNumber() == 1 ? routedAt.remove(o.intentId()) : null;
            if (created == null) {
                throw new IllegalStateException("response for an attempt this router never routed: " + o.attemptId());
            }
            deliver(seen);
            if (!o.outcome().isFinal()) {
                open.put(o.attemptId(), o.psp());
                resolution.resolver().onIndeterminate(
                        new PendingAttempt(o.attemptId(), o.intentId(), o.psp(), o.bank(), o.method(),
                                ResolutionSurvival.Kind.of(o.outcome()), created, o.timeMillis()),
                        o.timeMillis());
            }
            if (cascading != null) {
                afterResponse(o);
            }
            return;
        }
        if (o.outcome().isFinal() && open.remove(o.attemptId()) != null) {
            deliver(seen);
            resolution.resolver().onResolved(o.attemptId(), o.outcome(), o.timeMillis());
            if (cascading != null) {
                IntentCascade cascade = intents.remove(o.intentId());
                if (cascade != null) {
                    cascade.onResolved(o.outcome()); // always a stop: indeterminate never cascades
                }
            }
        }
    }

    private void afterResponse(Observation o) {
        IntentCascade cascade = intents.get(o.intentId());
        if (cascade == null || cascade.attempts() != o.attemptNumber()) {
            throw new IllegalStateException("response for attempt " + o.attemptNumber() + " of intent "
                    + o.intentId() + " does not match the router's cascade state");
        }
        switch (cascade.onResponse(o.outcome(), o.timeMillis())) {
            case IntentCascade.Cascade c -> actions.retry(o.intentId());
            case IntentCascade.Stop stop -> intents.remove(o.intentId());
            case IntentCascade.AwaitResolution await -> { } // the resolver takes over
        }
    }

    private void deliver(ObservedOutcome seen) {
        policy.observe(seen);
        for (HealthDetector d : shadows) {
            d.observe(seen);
        }
    }

    /** Scheduler for the resolver: runs on the simulator's event queue. */
    @Override
    public void at(long timeMillis, Runnable task) {
        requireActions().at(timeMillis, a -> task.run());
    }

    /** Status-API client for the gate, and only the gate (enforced by an architecture test). */
    @Override
    public void check(long attemptId, boolean customerInitiated) {
        RouterActions a = requireActions();
        if (costs != null) {
            String psp = open.get(attemptId);
            if (psp != null) {
                costs.checkSent(psp, a.now());
            }
        }
        a.statusCheck(attemptId, customerInitiated);
    }

    private RouterActions requireActions() {
        if (actions == null) {
            throw new IllegalStateException("no simulator actions yet: nothing observed");
        }
        return actions;
    }

    private static ObservedOutcome.Source source(Observation.Source s) {
        return switch (s) {
            case RESPONSE -> ObservedOutcome.Source.RESPONSE;
            case WEBHOOK -> ObservedOutcome.Source.WEBHOOK;
            case STATUS_CHECK -> ObservedOutcome.Source.STATUS_CHECK;
        };
    }
}
