package io.railguard.ope.log;

import io.railguard.core.outcome.Outcome;
import io.railguard.core.payment.PaymentContext;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

/**
 * One routing decision as the router logged it, with everything the router later learned about its
 * outcome (DESIGN §9). Built only from router-visible data: the decision (context, candidates, chosen
 * PSP, propensity) and the observations of its attempt (PSP response, then webhook or status check).
 *
 * @param attemptId    attempt id
 * @param context      the payment context the policy saw
 * @param decidedAt    decision time, epoch ms
 * @param candidates   the PSPs the policy could choose from
 * @param chosen       the PSP it chose; one of {@code candidates}
 * @param propensity   probability of {@code chosen} under the logging policy, in (0, 1]
 * @param bank         payer bank (the context's bank)
 * @param response     kind of the PSP's first answer
 * @param respondedAt  when that answer arrived, epoch ms, ≥ {@code decidedAt}
 * @param knownAt      when the router learned the final outcome; {@code respondedAt} for a final
 *                     response, {@link #NEVER} if it never learned it
 * @param outcome      the final outcome learned, or {@code null} if never learned
 */
public record LogRecord(
        long attemptId,
        PaymentContext context,
        long decidedAt,
        List<String> candidates,
        String chosen,
        double propensity,
        ResponseKind response,
        long respondedAt,
        long knownAt,
        Outcome outcome) {

    /** {@link #knownAt()} of an attempt whose outcome the router never learned. */
    public static final long NEVER = -1;

    public LogRecord {
        Objects.requireNonNull(context, "context");
        candidates = List.copyOf(Objects.requireNonNull(candidates, "candidates"));
        Objects.requireNonNull(chosen, "chosen");
        Objects.requireNonNull(response, "response");
        if (candidates.isEmpty() || new HashSet<>(candidates).size() != candidates.size()) {
            throw new IllegalArgumentException("candidates must be non-empty without duplicates: " + candidates);
        }
        if (!candidates.contains(chosen)) {
            throw new IllegalArgumentException("chosen PSP " + chosen + " is not a candidate: " + candidates);
        }
        if (!(propensity > 0 && propensity <= 1)) {
            throw new IllegalArgumentException("propensity must be in (0, 1]: " + propensity);
        }
        if (respondedAt < decidedAt) {
            throw new IllegalArgumentException("response before decision: " + respondedAt + " < " + decidedAt);
        }
        if (outcome != null && !outcome.isFinal()) {
            throw new IllegalArgumentException("outcome must be final: " + outcome.kind());
        }
        if (response == ResponseKind.FINAL) {
            if (outcome == null || knownAt != respondedAt) {
                throw new IllegalArgumentException("a final response is known when it arrives");
            }
        } else if (knownAt == NEVER) {
            if (outcome != null) {
                throw new IllegalArgumentException("an outcome never learned has no value");
            }
        } else if (outcome == null || knownAt < respondedAt) {
            throw new IllegalArgumentException("a learned outcome needs a value and a time ≥ the response");
        }
    }

    /** Index of {@link #chosen()} in {@link #candidates()}. */
    public int chosenIndex() {
        return candidates.indexOf(chosen);
    }

    /** Whether the router knew the final outcome at time {@code t}. */
    public boolean knownBy(long t) {
        return knownAt != NEVER && knownAt <= t;
    }
}
