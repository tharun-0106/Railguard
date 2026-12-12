package io.railguard.experiments.ope;

import io.railguard.core.outcome.Outcome;
import io.railguard.core.payment.PaymentContext;
import io.railguard.core.routing.Decision;
import io.railguard.ope.log.LogRecord;
import io.railguard.ope.log.ResponseKind;
import io.railguard.sim.world.Observation;
import io.railguard.sim.world.RouterActions;
import io.railguard.sim.world.SimRouter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Records a run's decision log for off-policy evaluation (DESIGN §9) from what the router sees and
 * nothing else: each decision (context, candidates, chosen PSP, propensity) as the router returns it,
 * then its attempt's PSP response and the first final outcome a webhook or status check reports, with
 * the times the router received them. It wraps the run's router and only watches, so the run's
 * decisions, checks and results hash are exactly those of the unwrapped router.
 *
 * <p>One attempt per intent: a cascading router is refused. Not thread-safe; one per run.
 */
public final class DecisionLog {

    private static final class Entry {
        final PaymentContext context;
        final long decidedAt;
        final List<String> candidates;
        final String chosen;
        final double propensity;
        long attemptId = -1;
        ResponseKind response;
        long respondedAt;
        long knownAt = LogRecord.NEVER;
        Outcome outcome;

        Entry(PaymentContext context, long decidedAt, List<String> candidates, String chosen, double propensity) {
            this.context = context;
            this.decidedAt = decidedAt;
            this.candidates = candidates;
            this.chosen = chosen;
            this.propensity = propensity;
        }
    }

    private final List<Entry> entries = new ArrayList<>();
    private final Map<Long, Entry> byIntent = new HashMap<>(); // lookup only
    private final Map<List<String>, List<String>> candidateLists = new HashMap<>(); // lookup only: shares equal lists

    /** A factory whose routers are {@code inner}'s, watched by {@code log}. */
    public static SimRouter.Factory recording(SimRouter.Factory inner, DecisionLog log) {
        Objects.requireNonNull(inner, "inner");
        Objects.requireNonNull(log, "log");
        return (pspIds, rngs) -> {
            SimRouter router = inner.create(pspIds, rngs);
            return new SimRouter() {
                @Override
                public Decision route(PaymentContext context, long nowMillis) {
                    Decision d = router.route(context, nowMillis);
                    log.decided(context, d, nowMillis);
                    return d;
                }

                @Override
                public void onObservation(Observation observation, RouterActions actions) {
                    log.observed(observation);
                    router.onObservation(observation, actions);
                }
            };
        };
    }

    void decided(PaymentContext context, Decision d, long now) {
        List<String> names = List.copyOf(d.candidates().stream().map(Decision.Candidate::psp).toList());
        List<String> shared = candidateLists.computeIfAbsent(names, k -> names);
        Entry e = new Entry(context, now, shared, d.chosenPsp(), d.propensity());
        if (byIntent.put(context.intentId(), e) != null) {
            throw new IllegalStateException("intent " + context.intentId()
                    + " routed twice: the decision log supports one attempt per intent (no cascade)");
        }
        entries.add(e);
    }

    void observed(Observation o) {
        Entry e = byIntent.get(o.intentId());
        if (e == null || o.attemptNumber() != 1) {
            throw new IllegalStateException("observation for an attempt the log did not see: " + o);
        }
        switch (o.source()) {
            case RESPONSE -> {
                e.attemptId = o.attemptId();
                e.response = ResponseKind.of(o.outcome());
                e.respondedAt = o.timeMillis();
                if (o.outcome().isFinal()) {
                    e.knownAt = o.timeMillis();
                    e.outcome = o.outcome();
                }
            }
            case WEBHOOK, STATUS_CHECK -> {
                if (o.outcome().isFinal() && e.knownAt == LogRecord.NEVER) {
                    e.knownAt = o.timeMillis();
                    e.outcome = o.outcome();
                }
            }
        }
    }

    /** Decisions so far. */
    public int size() {
        return entries.size();
    }

    /** The log, in decision order; every decision must have had its PSP response. */
    public List<LogRecord> records() {
        List<LogRecord> out = new ArrayList<>(entries.size());
        for (Entry e : entries) {
            if (e.response == null) {
                throw new IllegalStateException("intent " + e.context.intentId() + " has no PSP response");
            }
            out.add(new LogRecord(e.attemptId, e.context, e.decidedAt, e.candidates, e.chosen, e.propensity,
                    e.response, e.respondedAt, e.knownAt, e.outcome));
        }
        return out;
    }
}
