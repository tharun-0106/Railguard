package io.railguard.sim.world;

import io.railguard.core.outcome.Outcome;
import io.railguard.core.payment.PaymentMethod;
import io.railguard.core.status.StatusCheckResult;

/**
 * Something the router can see: a PSP response, a delivered webhook or a status-check answer. Never
 * carries ground truth the router could not have observed.
 *
 * @param timeMillis    when the router receives it
 * @param source        response, webhook or status check
 * @param attemptNumber 1 for the intent's first attempt, 2 for the next, and so on
 * @param outcome       the response outcome, the final outcome a webhook reports, or for a status check
 *                      the resolved outcome ({@link Outcome#PENDING} if still pending or unavailable)
 * @param checkResult   the status API's answer for {@link Source#STATUS_CHECK}, otherwise null
 */
public record Observation(
        long timeMillis, Source source, long attemptId, long intentId, int attemptNumber, String psp, String bank,
        PaymentMethod method, Outcome outcome, StatusCheckResult checkResult) {

    public enum Source {
        RESPONSE,
        WEBHOOK,
        STATUS_CHECK
    }
}
