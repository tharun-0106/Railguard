package io.railguard.service.store;

import io.railguard.core.payment.PaymentMethod;
import io.railguard.core.routing.Decision;
import io.railguard.core.routing.ObservedOutcome;
import java.util.List;
import java.util.Objects;

/** Rows of the live router's tables (DESIGN §12). Times are epoch milliseconds. */
public final class Rows {

    private Rows() {}

    /** Final states of an intent; every other state is still open. */
    public static final List<String> TERMINAL_STATES = List.of("SUCCEEDED", "FAILED_DEFINITE");

    /** {@code payment_intents}: the context the intent was first routed with, and its cascade state. */
    public record Intent(long intentId, PaymentMethod method, long amountPaise, int amountBand, String bank,
            String state, long createdAt) {
        public Intent {
            Objects.requireNonNull(method, "method");
            Objects.requireNonNull(bank, "bank");
            Objects.requireNonNull(state, "state");
        }
    }

    /**
     * An outcome as stored: its kind ({@link io.railguard.core.outcome.Outcome#kind()}) and decline code
     * (null unless a decline).
     */
    public record StoredOutcome(String kind, String code) {
        public StoredOutcome {
            Objects.requireNonNull(kind, "kind");
        }
    }

    /**
     * {@code attempts}: one attempt of an intent. The response and the final outcome carry the engine's
     * observation sequence number, the order a rebuild replays them in.
     *
     * @param response    the PSP's synchronous answer; null while in flight
     * @param finalSource how the final outcome of an indeterminate attempt was learned; null otherwise
     */
    public record Attempt(long attemptId, long intentId, int attemptNumber, String attemptKey, String psp, String bank,
            PaymentMethod method, long createdAt, StoredOutcome response, Long respondedAt, Long latencyMs,
            Long responseSeq, StoredOutcome finalOutcome, ObservedOutcome.Source finalSource, Long finalAt,
            Long finalSeq) {
        public Attempt {
            Objects.requireNonNull(attemptKey, "attemptKey");
            Objects.requireNonNull(psp, "psp");
            Objects.requireNonNull(bank, "bank");
            Objects.requireNonNull(method, "method");
        }

        /** A new attempt, in flight. */
        public static Attempt routed(long attemptId, long intentId, int attemptNumber, String attemptKey, String psp,
                String bank, PaymentMethod method, long createdAt) {
            return new Attempt(attemptId, intentId, attemptNumber, attemptKey, psp, bank, method, createdAt, null, null,
                    null, null, null, null, null, null);
        }
    }

    /** {@code decisions}: the routing decision of one attempt, with its propensity (R7). */
    public record DecisionRow(long attemptId, Decision decision, long decidedAt) {
        public DecisionRow {
            Objects.requireNonNull(decision, "decision");
        }
    }

    /**
     * {@code status_checks}: one check sent through the gate. Its id is the engine sequence number at
     * which it was sent; the result is null until the status API answers.
     */
    public record StatusCheck(long checkId, long attemptId, String psp, String bank, boolean customerInitiated,
            long sentAt, String result, String resultCode, Long answeredAt) {
        public StatusCheck {
            Objects.requireNonNull(psp, "psp");
            Objects.requireNonNull(bank, "bank");
        }
    }

    /** {@code webhook_events}: one webhook, unique per (PSP, event id). */
    public record Webhook(String psp, String eventId, long attemptId, StoredOutcome outcome, long receivedAt,
            boolean applied) {
        public Webhook {
            Objects.requireNonNull(psp, "psp");
            Objects.requireNonNull(eventId, "eventId");
            Objects.requireNonNull(outcome, "outcome");
        }
    }

    /** What a restart replays (DESIGN §12, implementation choices). */
    public record RebuildData(List<Intent> openIntents, List<Attempt> attempts, List<StatusCheck> checks,
            long firstAttemptsInWindow, long allocatorChecksInWindow, long maxSeq, long maxAttemptId, long maxTime) {
        public RebuildData {
            openIntents = List.copyOf(openIntents);
            attempts = List.copyOf(attempts);
            checks = List.copyOf(checks);
        }
    }
}
