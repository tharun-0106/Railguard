package io.railguard.sim.world;

import io.railguard.core.outcome.Outcome;
import java.util.Arrays;

/**
 * Counters collected during a run for the calibration report: response categories per bank, PSP and
 * method, pending and timeout ground truth, webhooks and arrivals per local hour.
 */
public final class CalibrationStats {

    /** Response categories, in the order of the counter arrays' second index. */
    public enum Kind {
        SUCCESS,
        BUSINESS_DECLINE,
        TECHNICAL_DECLINE,
        PENDING,
        TIMEOUT;

        static Kind of(Outcome outcome) {
            return switch (outcome) {
                case Outcome.Success s -> SUCCESS;
                case Outcome.BusinessDecline d -> BUSINESS_DECLINE;
                case Outcome.TechnicalDecline d -> TECHNICAL_DECLINE;
                case Outcome.Pending p -> PENDING;
                case Outcome.Timeout t -> TIMEOUT;
            };
        }
    }

    private static final int KINDS = Kind.values().length;

    private final long[][] byBank;
    private final long[][] byPsp;
    private final long[][] byMethod;
    private final long[] byHour = new long[24];
    private long peakAttempts;
    private long pendingTrueSuccess;
    private long timeoutTrueSuccess;
    private long webhooksSent;
    private long webhooksLost;
    private long webhooksDelivered;
    private long[] pendingDelays = new long[1024];
    private int pendingDelayCount;

    CalibrationStats(int psps, int banks, int methods) {
        byBank = new long[banks][KINDS];
        byPsp = new long[psps][KINDS];
        byMethod = new long[methods][KINDS];
    }

    void recordAttempt(Attempt a, int methodIndex, int hour, boolean peak) {
        int k = Kind.of(a.response).ordinal();
        byBank[a.bank][k]++;
        byPsp[a.psp][k]++;
        byMethod[methodIndex][k]++;
        byHour[hour]++;
        if (peak) {
            peakAttempts++;
        }
        if (a.response instanceof Outcome.Pending) {
            if (a.trueOutcome instanceof Outcome.Success) {
                pendingTrueSuccess++;
            }
            if (pendingDelayCount == pendingDelays.length) {
                pendingDelays = Arrays.copyOf(pendingDelays, pendingDelays.length * 2);
            }
            pendingDelays[pendingDelayCount++] = a.resolvedAt - a.respondAt;
        } else if (a.response instanceof Outcome.Timeout && a.trueOutcome instanceof Outcome.Success) {
            timeoutTrueSuccess++;
        }
        if (a.isIndeterminate()) {
            if (a.webhookAt == Attempt.NO_WEBHOOK) {
                webhooksLost++;
            } else {
                webhooksSent++;
            }
        }
    }

    void recordWebhookDelivered() {
        webhooksDelivered++;
    }

    public long bank(int bank, Kind kind) {
        return byBank[bank][kind.ordinal()];
    }

    public long bankTotal(int bank) {
        return Arrays.stream(byBank[bank]).sum();
    }

    public long psp(int psp, Kind kind) {
        return byPsp[psp][kind.ordinal()];
    }

    public long pspTotal(int psp) {
        return Arrays.stream(byPsp[psp]).sum();
    }

    public long method(int method, Kind kind) {
        return byMethod[method][kind.ordinal()];
    }

    public long methodTotal(int method) {
        return Arrays.stream(byMethod[method]).sum();
    }

    public long total(Kind kind) {
        long sum = 0;
        for (long[] row : byBank) {
            sum += row[kind.ordinal()];
        }
        return sum;
    }

    public long attempts() {
        long sum = 0;
        for (int b = 0; b < byBank.length; b++) {
            sum += bankTotal(b);
        }
        return sum;
    }

    /** Attempts started in each local hour 0–23. */
    public long[] attemptsByHour() {
        return byHour.clone();
    }

    public long peakAttempts() {
        return peakAttempts;
    }

    /** Pending attempts whose true outcome was success. */
    public long pendingTrueSuccess() {
        return pendingTrueSuccess;
    }

    /** Timed-out attempts that actually succeeded. */
    public long timeoutTrueSuccess() {
        return timeoutTrueSuccess;
    }

    /** Webhooks scheduled for indeterminate attempts (whether or not delivered before the run ended). */
    public long webhooksSent() {
        return webhooksSent;
    }

    public long webhooksLost() {
        return webhooksLost;
    }

    /** Webhooks delivered before the run ended. */
    public long webhooksDelivered() {
        return webhooksDelivered;
    }

    /** {@code q}-quantile (0–1) of pending-to-final delay in ms, or 0 if nothing went pending. */
    public long pendingDelayQuantile(double q) {
        if (pendingDelayCount == 0) {
            return 0;
        }
        long[] sorted = Arrays.copyOf(pendingDelays, pendingDelayCount);
        Arrays.sort(sorted);
        int index = (int) Math.min(sorted.length - 1, Math.max(0, Math.ceil(q * sorted.length) - 1));
        return sorted[index];
    }
}
