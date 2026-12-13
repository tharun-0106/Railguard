package io.railguard.service.engine;

import io.railguard.core.outcome.DeclineCode;
import io.railguard.core.outcome.DeclineCodes;
import io.railguard.core.outcome.Outcome;
import io.railguard.core.payment.PaymentMethod;
import io.railguard.service.store.Rows.StoredOutcome;
import java.util.Optional;

/** Converts outcomes between API and storage form and router-core's {@link Outcome}. */
public final class Outcomes {

    private Outcomes() {}

    /** Outcome kinds as the API and the tables name them ({@link Outcome#kind()}). */
    public enum Kind {
        SUCCESS,
        BUSINESS_DECLINE,
        TECHNICAL_DECLINE,
        PENDING,
        TIMEOUT
    }

    /**
     * The outcome of {@code kind}; declines need a code from {@link DeclineCodes} of the matching
     * category whose network is the method's or the PSP's own, other kinds must not carry one.
     *
     * @throws InvalidRequestException if the code is missing, unknown or of the wrong kind
     */
    public static Outcome parse(Kind kind, String declineCode, PaymentMethod method) {
        return switch (kind) {
            case SUCCESS -> noCode(kind, declineCode, Outcome.SUCCESS);
            case PENDING -> noCode(kind, declineCode, Outcome.PENDING);
            case TIMEOUT -> noCode(kind, declineCode, Outcome.TIMEOUT);
            case BUSINESS_DECLINE -> new Outcome.BusinessDecline(code(kind, declineCode, method,
                    DeclineCode.Category.BUSINESS));
            case TECHNICAL_DECLINE -> new Outcome.TechnicalDecline(code(kind, declineCode, method,
                    DeclineCode.Category.TECHNICAL));
        };
    }

    public static StoredOutcome store(Outcome o) {
        return new StoredOutcome(o.kind(), switch (o) {
            case Outcome.BusinessDecline d -> d.code().code();
            case Outcome.TechnicalDecline d -> d.code().code();
            default -> null;
        });
    }

    /** The outcome a stored row describes; stored rows were validated when written. */
    public static Outcome load(StoredOutcome s) {
        return switch (Kind.valueOf(s.kind())) {
            case SUCCESS -> Outcome.SUCCESS;
            case PENDING -> Outcome.PENDING;
            case TIMEOUT -> Outcome.TIMEOUT;
            case BUSINESS_DECLINE -> new Outcome.BusinessDecline(DeclineCodes.require(s.code()));
            case TECHNICAL_DECLINE -> new Outcome.TechnicalDecline(DeclineCodes.require(s.code()));
        };
    }

    private static Outcome noCode(Kind kind, String code, Outcome outcome) {
        if (code != null) {
            throw new InvalidRequestException(kind + " takes no decline code");
        }
        return outcome;
    }

    private static DeclineCode code(Kind kind, String code, PaymentMethod method, DeclineCode.Category category) {
        if (code == null || code.isBlank()) {
            throw new InvalidRequestException(kind + " needs a declineCode");
        }
        Optional<DeclineCode> found = DeclineCodes.find(code);
        if (found.isEmpty()) {
            throw new InvalidRequestException("unknown decline code " + code);
        }
        DeclineCode c = found.get();
        if (c.category() != category) {
            throw new InvalidRequestException("decline code " + code + " is " + c.category() + ", not " + kind);
        }
        if (c.network() != DeclineCode.Network.PSP && c.network() != method.network()) {
            throw new InvalidRequestException("decline code " + code + " is a " + c.network() + " code; the attempt is "
                    + method);
        }
        return c;
    }
}
