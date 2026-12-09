package io.railguard.sim.audit;

import io.railguard.core.outcome.Outcome;
import io.railguard.core.payment.PaymentContext;
import io.railguard.core.routing.Decision;
import io.railguard.sim.world.Observation;
import io.railguard.sim.world.Observation.Source;
import io.railguard.sim.world.RouterActions;
import io.railguard.sim.world.SimRouter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Routers for audit tests: one compliant control and one deliberately broken router per injected
 * violation. All route round-robin by attempt number (attempt n goes to PSP n-1), propensity 1.
 */
final class TestRouters {

    private TestRouters() {}

    /** Attempt n of an intent goes to the n-th PSP (wrapping), deterministically. */
    abstract static class RoundRobin implements SimRouter {
        final List<String> psps;
        final Map<Long, Integer> attemptsByIntent = new HashMap<>();

        RoundRobin(List<String> psps) {
            this.psps = List.copyOf(psps);
        }

        @Override
        public Decision route(PaymentContext context, long nowMillis) {
            int n = attemptsByIntent.merge(context.intentId(), 1, Integer::sum);
            String psp = psps.get((n - 1) % psps.size());
            List<Decision.Candidate> candidates = psps.stream()
                    .map(id -> new Decision.Candidate(id, id.equals(psp) ? 1.0 : 0.0)).toList();
            return new Decision(policy(), candidates, psp, 1.0, "attempt " + n);
        }

        String policy() {
            return getClass().getSimpleName();
        }

        static boolean indeterminate(Observation o) {
            return o.source() == Source.RESPONSE && !o.outcome().isFinal();
        }
    }

    /**
     * Compliant control: cascades (at most to attempt 2) only after the router knows the attempt was
     * technically declined, by response, webhook or status check; checks indeterminate attempts at
     * 90 s, 10 min and 60 min after it saw the response, stopping once resolved.
     */
    static final class Compliant extends RoundRobin {
        private final Set<Long> resolved = new HashSet<>();

        Compliant(List<String> psps) {
            super(psps);
        }

        @Override
        public void onObservation(Observation o, RouterActions actions) {
            if (o.outcome().isFinal()) {
                if (!resolved.add(o.attemptId())) {
                    return; // already acted on this attempt (webhook after a check, or the reverse)
                }
                if (o.outcome() instanceof Outcome.TechnicalDecline && o.attemptNumber() < 2) {
                    actions.retry(o.intentId());
                }
                return;
            }
            if (indeterminate(o)) {
                long attempt = o.attemptId();
                for (long delay : new long[] {90_000, 600_000, 3_600_000}) {
                    actions.at(o.timeMillis() + delay, a -> {
                        if (!resolved.contains(attempt)) {
                            a.statusCheck(attempt, false);
                        }
                    });
                }
            }
        }
    }

    /** R1: retries business declines. */
    static final class BusinessRetry extends RoundRobin {
        BusinessRetry(List<String> psps) {
            super(psps);
        }

        @Override
        public void onObservation(Observation o, RouterActions actions) {
            if (o.outcome() instanceof Outcome.BusinessDecline && o.attemptNumber() < 2) {
                actions.retry(o.intentId());
            }
        }
    }

    /** R2 (and R3 when the abandoned attempt succeeds after all): cascades on pending and timeout. */
    static final class CascadeOnIndeterminate extends RoundRobin {
        CascadeOnIndeterminate(List<String> psps) {
            super(psps);
        }

        @Override
        public void onObservation(Observation o, RouterActions actions) {
            if (indeterminate(o) && o.attemptNumber() < 2) {
                actions.retry(o.intentId());
            }
        }
    }

    /** R4: checks 60 s after the response, before the 90 s minimum. */
    static final class EarlyCheck extends RoundRobin {
        EarlyCheck(List<String> psps) {
            super(psps);
        }

        @Override
        public void onObservation(Observation o, RouterActions actions) {
            if (indeterminate(o) && o.outcome() instanceof Outcome.Pending) {
                actions.at(o.timeMillis() + 60_000, a -> a.statusCheck(o.attemptId(), false));
            }
        }
    }

    /** R4: checks each pending attempt four times within two hours. */
    static final class TooManyChecks extends RoundRobin {
        TooManyChecks(List<String> psps) {
            super(psps);
        }

        @Override
        public void onObservation(Observation o, RouterActions actions) {
            if (indeterminate(o) && o.outcome() instanceof Outcome.Pending) {
                for (int k = 1; k <= 4; k++) {
                    actions.at(o.timeMillis() + 100_000L * k, a -> a.statusCheck(o.attemptId(), false));
                }
            }
        }
    }

    /**
     * R5: collects {@code batch} pending attempts, then checks all of them in the same millisecond,
     * two minutes after the last one responded. Each attempt is checked once, after 90 s.
     */
    static final class Storm extends RoundRobin {
        private final int batch;
        private final List<Long> pending = new ArrayList<>();
        private boolean fired;

        Storm(List<String> psps, int batch) {
            super(psps);
            this.batch = batch;
        }

        @Override
        public void onObservation(Observation o, RouterActions actions) {
            if (fired || !(indeterminate(o) && o.outcome() instanceof Outcome.Pending)) {
                return;
            }
            pending.add(o.attemptId());
            if (pending.size() == batch) {
                fired = true;
                List<Long> all = List.copyOf(pending);
                actions.at(o.timeMillis() + 120_000, a -> all.forEach(id -> a.statusCheck(id, false)));
            }
        }
    }

    /** R7: records propensity 0. */
    static final class ZeroPropensity extends RoundRobin {
        ZeroPropensity(List<String> psps) {
            super(psps);
        }

        @Override
        public Decision route(PaymentContext context, long nowMillis) {
            Decision d = super.route(context, nowMillis);
            return new Decision(d.policy(), d.candidates(), d.chosenPsp(), 0.0, d.reason());
        }
    }

    /** R8: peeks at ground truth on its first observation. Records what it got. */
    static final class GroundTruthPeek extends RoundRobin {
        private final Supplier<Double> peek;
        final List<Double> seen = new ArrayList<>();

        GroundTruthPeek(List<String> psps, Supplier<Double> peek) {
            super(psps);
            this.peek = peek;
        }

        @Override
        public void onObservation(Observation o, RouterActions actions) {
            if (seen.isEmpty()) {
                seen.add(peek.get());
            }
        }
    }
}
