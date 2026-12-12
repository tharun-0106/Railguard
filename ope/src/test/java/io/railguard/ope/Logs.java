package io.railguard.ope;

import io.railguard.core.outcome.DeclineCodes;
import io.railguard.core.outcome.Outcome;
import io.railguard.core.payment.PaymentContext;
import io.railguard.core.payment.PaymentMethod;
import io.railguard.ope.log.LogRecord;
import io.railguard.ope.log.ResponseKind;
import java.util.List;

/** Test helpers for building decision logs. */
public final class Logs {

    public static final long T0 = 1_756_684_800_000L;
    public static final List<String> AB = List.of("psp-a", "psp-b");
    public static final Outcome TECH = new Outcome.TechnicalDecline(DeclineCodes.UPI_DEBIT_FAILED);
    public static final Outcome BUSINESS = new Outcome.BusinessDecline(DeclineCodes.UPI_INSUFFICIENT_FUNDS);

    private Logs() {}

    public static PaymentContext ctx(long id, String bank) {
        return new PaymentContext(id, PaymentMethod.UPI_INTENT, 10_000, 0, bank, 12);
    }

    /** A decision answered with a final outcome {@code latency} ms later. */
    public static LogRecord answered(long id, String psp, double propensity, long decidedAt, Outcome outcome) {
        return new LogRecord(id, ctx(id, "bank-a"), decidedAt, AB, psp, propensity, ResponseKind.FINAL,
                decidedAt + 1_000, decidedAt + 1_000, outcome);
    }

    /** A decision that went pending 1 s later and was learned at {@code knownAt} ({@link LogRecord#NEVER} if never). */
    public static LogRecord pending(long id, String psp, double propensity, long decidedAt, long knownAt,
            Outcome outcome) {
        return new LogRecord(id, ctx(id, "bank-a"), decidedAt, AB, psp, propensity, ResponseKind.PENDING,
                decidedAt + 1_000, knownAt, outcome);
    }
}
