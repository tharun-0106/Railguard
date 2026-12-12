package io.railguard.core.cascade;

import io.railguard.core.outcome.Outcome;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * The cascade state machine of one payment intent (DESIGN §8.6):
 *
 * <pre>
 * CREATED → ATTEMPTING(psp, n) → SUCCEEDED | FAILED_DEFINITE | CASCADING | INDETERMINATE
 * CASCADING → ATTEMPTING(untried psp, n + 1)
 * INDETERMINATE → SUCCEEDED | FAILED_DEFINITE
 * </pre>
 *
 * <ul>
 *   <li>A success ends the intent ({@code SUCCEEDED}).</li>
 *   <li>A business decline ends it ({@code FAILED_DEFINITE}): never retried.</li>
 *   <li>A technical decline is a definite failure of that attempt. The intent cascades
 *       ({@code CASCADING}) to an untried PSP if the {@link CascadeRules} allow it, otherwise it ends
 *       ({@code FAILED_DEFINITE}).</li>
 *   <li>A pending or timed-out response makes the intent {@code INDETERMINATE}: it never cascades. The
 *       resolver learns the final outcome, which ends the intent, even when that outcome is a technical
 *       decline (by then the user has left the checkout).</li>
 * </ul>
 *
 * <p>The machine is the guard, not advice: {@link #begin} refuses an attempt unless the intent is new
 * or cascading, so a caller cannot start an attempt after a success, a business decline or an
 * indeterminate response. Each attempt gets its {@link AttemptKey}. Not thread-safe; time comes from
 * the caller.
 */
public final class IntentCascade {

    public enum State {
        CREATED,
        ATTEMPTING,
        INDETERMINATE,
        CASCADING,
        SUCCEEDED,
        FAILED_DEFINITE
    }

    /** Why an intent stopped. */
    public enum StopReason {
        SUCCEEDED,
        BUSINESS_DECLINE,
        MAX_ATTEMPTS,
        USER_TIME_BUDGET,
        NO_UNTRIED_PSP,
        RESOLVED_AFTER_INDETERMINATE
    }

    /** What happens next, after a response or a resolution. */
    public sealed interface Next {}

    /** The intent is over: no further attempt, whatever arrives later. */
    public record Stop(StopReason reason) implements Next {}

    /** Hand the indeterminate attempt to the resolver; the intent waits for its final outcome. */
    public record AwaitResolution() implements Next {}

    /**
     * Start the next attempt now, at one of {@code untried} (in the order the PSPs were given), with key
     * {@code next}.
     */
    public record Cascade(Set<String> untried, AttemptKey next) implements Next {}

    private final long intentId;
    private final List<String> psps;
    private final CascadeRules rules;
    private final List<String> tried = new ArrayList<>();
    private State state = State.CREATED;
    private long firstAttemptAt;

    /**
     * @param psps every PSP the intent may go to; a cascade picks among those not tried yet
     */
    public IntentCascade(long intentId, List<String> psps, CascadeRules rules) {
        this.intentId = intentId;
        this.psps = List.copyOf(Objects.requireNonNull(psps, "psps"));
        if (this.psps.isEmpty() || new LinkedHashSet<>(this.psps).size() != this.psps.size()) {
            throw new IllegalArgumentException("psps must be non-empty without duplicates: " + psps);
        }
        this.rules = Objects.requireNonNull(rules, "rules");
    }

    public long intentId() {
        return intentId;
    }

    public State state() {
        return state;
    }

    /** Attempts started so far. */
    public int attempts() {
        return tried.size();
    }

    /** PSPs tried so far, in attempt order. */
    public List<String> tried() {
        return Collections.unmodifiableList(tried);
    }

    /** Whether the intent has ended: nothing may happen to it any more. */
    public boolean isTerminal() {
        return state == State.SUCCEEDED || state == State.FAILED_DEFINITE;
    }

    /** The PSPs a new attempt may use now: every PSP before the first attempt, the untried ones when cascading. */
    public Set<String> eligible() {
        if (state != State.CREATED && state != State.CASCADING) {
            throw new IllegalStateException("intent " + intentId + " may not start an attempt in state " + state);
        }
        return untried();
    }

    /**
     * Starts an attempt at {@code psp} at {@code nowMillis}.
     *
     * @return the attempt's idempotency key
     * @throws IllegalStateException    unless the intent is new or cascading
     * @throws IllegalArgumentException if {@code psp} is unknown or was already tried
     */
    public AttemptKey begin(String psp, long nowMillis) {
        if (!eligible().contains(psp)) {
            throw new IllegalArgumentException("intent " + intentId + " may not attempt " + psp + "; eligible "
                    + untried());
        }
        if (state == State.CREATED) {
            firstAttemptAt = nowMillis;
        }
        tried.add(psp);
        state = State.ATTEMPTING;
        return new AttemptKey(intentId, tried.size());
    }

    /**
     * The current attempt's synchronous response (final, pending or timeout) arrived at {@code nowMillis}.
     *
     * @throws IllegalStateException unless an attempt is in flight
     */
    public Next onResponse(Outcome response, long nowMillis) {
        Objects.requireNonNull(response, "response");
        if (state != State.ATTEMPTING) {
            throw new IllegalStateException("intent " + intentId + " has no attempt in flight (state " + state + ")");
        }
        return switch (response) {
            case Outcome.Success s -> stop(State.SUCCEEDED, StopReason.SUCCEEDED);
            case Outcome.BusinessDecline d -> stop(State.FAILED_DEFINITE, StopReason.BUSINESS_DECLINE);
            case Outcome.TechnicalDecline d -> afterTechnicalDecline(nowMillis);
            case Outcome.Pending p -> awaitResolution();
            case Outcome.Timeout t -> awaitResolution();
        };
    }

    /**
     * The final outcome of the indeterminate attempt was learned (webhook or status check). The intent
     * ends whatever the outcome: an indeterminate attempt never leads to a cascade.
     *
     * @throws IllegalStateException    unless the intent is indeterminate
     * @throws IllegalArgumentException if {@code outcome} is not final
     */
    public Next onResolved(Outcome outcome) {
        Objects.requireNonNull(outcome, "outcome");
        if (state != State.INDETERMINATE) {
            throw new IllegalStateException("intent " + intentId + " is not indeterminate (state " + state + ")");
        }
        if (!outcome.isFinal()) {
            throw new IllegalArgumentException("a resolution must be final, was " + outcome.kind());
        }
        return stop(outcome instanceof Outcome.Success ? State.SUCCEEDED : State.FAILED_DEFINITE,
                StopReason.RESOLVED_AFTER_INDETERMINATE);
    }

    private Next afterTechnicalDecline(long nowMillis) {
        if (tried.size() >= rules.maxAttempts()) {
            return stop(State.FAILED_DEFINITE, StopReason.MAX_ATTEMPTS);
        }
        if (nowMillis - firstAttemptAt > rules.userBudgetMillis()) {
            return stop(State.FAILED_DEFINITE, StopReason.USER_TIME_BUDGET);
        }
        Set<String> untried = untried();
        if (untried.isEmpty()) {
            return stop(State.FAILED_DEFINITE, StopReason.NO_UNTRIED_PSP);
        }
        state = State.CASCADING;
        return new Cascade(untried, new AttemptKey(intentId, tried.size() + 1));
    }

    private Next awaitResolution() {
        state = State.INDETERMINATE;
        return new AwaitResolution();
    }

    private Next stop(State end, StopReason reason) {
        state = end;
        return new Stop(reason);
    }

    private Set<String> untried() {
        Set<String> out = new LinkedHashSet<>();
        for (String p : psps) {
            if (!tried.contains(p)) {
                out.add(p);
            }
        }
        return Collections.unmodifiableSet(out);
    }
}
