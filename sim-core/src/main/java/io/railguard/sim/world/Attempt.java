package io.railguard.sim.world;

import io.railguard.core.outcome.Outcome;
import io.railguard.core.payment.PaymentMethod;

/**
 * One attempt of a payment intent at a PSP, with its simulator ground truth. Owned by
 * {@link PaymentWorld}; the router never sees this object, only {@link Observation}s and status-check
 * results.
 */
public final class Attempt {

    /** {@link #webhookAt()} when the webhook is lost or none is sent. */
    public static final long NO_WEBHOOK = -1;

    final long id;
    final long intentId;
    final int attemptNumber;
    final int psp;
    final int bank;
    final PaymentMethod method;
    final int band;
    final long amountPaise;
    final long createdAt;
    long respondAt;
    Outcome response;
    Outcome trueOutcome;
    long resolvedAt;
    long webhookAt = NO_WEBHOOK;

    Attempt(long id, long intentId, int attemptNumber, int psp, int bank, PaymentMethod method, int band,
            long amountPaise, long createdAt) {
        this.id = id;
        this.intentId = intentId;
        this.attemptNumber = attemptNumber;
        this.psp = psp;
        this.bank = bank;
        this.method = method;
        this.band = band;
        this.amountPaise = amountPaise;
        this.createdAt = createdAt;
    }

    public long id() {
        return id;
    }

    public long intentId() {
        return intentId;
    }

    /** 1 for the intent's first attempt, 2 for the next, and so on. */
    public int attemptNumber() {
        return attemptNumber;
    }

    public int psp() {
        return psp;
    }

    public int bank() {
        return bank;
    }

    public PaymentMethod method() {
        return method;
    }

    public int band() {
        return band;
    }

    public long amountPaise() {
        return amountPaise;
    }

    public long createdAt() {
        return createdAt;
    }

    /** When the PSP's synchronous response (or the timeout) reaches the router. */
    public long respondAt() {
        return respondAt;
    }

    /** What the PSP answered: final, pending or timeout. */
    public Outcome response() {
        return response;
    }

    /** Ground truth: the final outcome, known to the simulator from creation. */
    public Outcome trueOutcome() {
        return trueOutcome;
    }

    /** When the true outcome became final at the bank (status checks before this return pending). */
    public long resolvedAt() {
        return resolvedAt;
    }

    public long webhookAt() {
        return webhookAt;
    }

    public boolean isIndeterminate() {
        return !response.isFinal();
    }
}
