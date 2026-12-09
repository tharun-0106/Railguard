package io.railguard.core.outcome;

import java.util.Objects;

/**
 * Result of a payment attempt as a PSP reports it.
 *
 * <p>{@link Success}, {@link BusinessDecline} and {@link TechnicalDecline} are final. {@link Pending}
 * and {@link Timeout} are indeterminate: the true outcome exists but is not yet known, and the
 * attempt must be resolved (webhook or status check) before anything else happens to the intent.
 */
public sealed interface Outcome {

    Success SUCCESS = new Success();
    Pending PENDING = new Pending();
    Timeout TIMEOUT = new Timeout();

    /** True for success and declines; false for pending and timeout. */
    boolean isFinal();

    /** Short stable name, used in logs and result records. */
    String kind();

    /** Money moved. */
    record Success() implements Outcome {
        @Override
        public boolean isFinal() {
            return true;
        }

        @Override
        public String kind() {
            return "SUCCESS";
        }
    }

    /** Declined for a reason a retry cannot fix (customer, funds, limits, risk). Never retried. */
    record BusinessDecline(DeclineCode code) implements Outcome {
        public BusinessDecline {
            Objects.requireNonNull(code, "code");
            if (!code.isBusiness()) {
                throw new IllegalArgumentException("not a business decline code: " + code.code());
            }
        }

        @Override
        public boolean isFinal() {
            return true;
        }

        @Override
        public String kind() {
            return "BUSINESS_DECLINE";
        }
    }

    /** Declined by a system fault (PSP, network or bank). Definitely failed; may cascade. */
    record TechnicalDecline(DeclineCode code) implements Outcome {
        public TechnicalDecline {
            Objects.requireNonNull(code, "code");
            if (!code.isTechnical()) {
                throw new IllegalArgumentException("not a technical decline code: " + code.code());
            }
        }

        @Override
        public boolean isFinal() {
            return true;
        }

        @Override
        public String kind() {
            return "TECHNICAL_DECLINE";
        }
    }

    /** Accepted but not yet resolved; the true outcome arrives later. */
    record Pending() implements Outcome {
        @Override
        public boolean isFinal() {
            return false;
        }

        @Override
        public String kind() {
            return "PENDING";
        }
    }

    /** The PSP did not answer in time; the true outcome is hidden. */
    record Timeout() implements Outcome {
        @Override
        public boolean isFinal() {
            return false;
        }

        @Override
        public String kind() {
            return "TIMEOUT";
        }
    }
}
