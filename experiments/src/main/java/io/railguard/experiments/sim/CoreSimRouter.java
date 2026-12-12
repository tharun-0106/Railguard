package io.railguard.experiments.sim;

import io.railguard.core.health.HealthDetector;
import io.railguard.core.payment.PaymentContext;
import io.railguard.core.posterior.ResolutionSurvival;
import io.railguard.core.resolution.PendingAttempt;
import io.railguard.core.resolution.PendingResolver;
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
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Runs router-core components in the simulator: a {@link RoutingPolicy} chooses PSPs, a
 * {@link PendingResolver} spends status checks on indeterminate attempts, and every check goes through
 * the resolver's {@link StatusCheckGate}. The router sees only payment contexts and observations.
 *
 * <p>It delivers each attempt's first final outcome exactly once, in one event: to the policy, then
 * the outage detectors, then the resolver (a webhook arriving after a status check already resolved
 * the attempt is ignored). The resolver also hears of every routed intent, which earns a budgeted
 * resolver its check credit. It does not
 * cascade: one attempt per intent. Shadow outage detectors, if any, receive exactly what the policy
 * receives, after it; they only watch (detection metrics, threshold tuning) and never affect routing.
 * Not thread-safe; one per run.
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

    private final RoutingPolicy policy;
    private final Resolution resolution;
    private final List<HealthDetector> shadows;
    private RouterActions actions;
    // When each intent's attempt was routed, until its response arrives. Lookup only.
    private final Map<Long, Long> routedAt = new HashMap<>();
    // Indeterminate attempts whose final outcome the router has not learned yet. Lookup only.
    private final Set<Long> open = new HashSet<>();

    public CoreSimRouter(RoutingPolicy policy, ResolutionFactory resolution) {
        this(policy, resolution, List.of());
    }

    /** @param shadows detectors fed every observation the policy gets; they do not route */
    public CoreSimRouter(RoutingPolicy policy, ResolutionFactory resolution, List<HealthDetector> shadows) {
        this.policy = Objects.requireNonNull(policy, "policy");
        this.shadows = List.copyOf(shadows);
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
        if (routedAt.put(context.intentId(), nowMillis) != null) {
            throw new IllegalStateException("this router does not cascade; intent " + context.intentId()
                    + " was routed twice");
        }
        resolution.resolver().onRouted(nowMillis);
        return policy.route(context, nowMillis);
    }

    @Override
    public void onObservation(Observation o, RouterActions routerActions) {
        this.actions = routerActions;
        ObservedOutcome seen = new ObservedOutcome(o.timeMillis(), source(o.source()), o.attemptId(), o.intentId(),
                o.psp(), o.bank(), o.method(), o.outcome());
        if (o.source() == Observation.Source.RESPONSE) {
            Long created = o.attemptNumber() == 1 ? routedAt.remove(o.intentId()) : null;
            if (created == null) {
                throw new IllegalStateException("response for an attempt this router never routed: " + o.attemptId());
            }
            deliver(seen);
            if (!o.outcome().isFinal()) {
                open.add(o.attemptId());
                resolution.resolver().onIndeterminate(
                        new PendingAttempt(o.attemptId(), o.intentId(), o.psp(), o.bank(), o.method(),
                                ResolutionSurvival.Kind.of(o.outcome()), created, o.timeMillis()),
                        o.timeMillis());
            }
            return;
        }
        if (o.outcome().isFinal() && open.remove(o.attemptId())) {
            deliver(seen);
            resolution.resolver().onResolved(o.attemptId(), o.outcome(), o.timeMillis());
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
        requireActions().statusCheck(attemptId, customerInitiated);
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
