package io.railguard.sim.world;

import io.railguard.core.outcome.Outcome;
import io.railguard.core.payment.PaymentMethod;

/**
 * Something the router can see: a PSP response or a delivered webhook. Never carries ground truth
 * the router could not have observed.
 *
 * @param timeMillis when the router receives it
 * @param source     response or webhook
 * @param outcome    the response outcome, or the final outcome a webhook reports
 */
public record Observation(
        long timeMillis, Source source, long attemptId, long intentId, String psp, String bank,
        PaymentMethod method, Outcome outcome) {

    public enum Source {
        RESPONSE,
        WEBHOOK
    }
}
