package io.railguard.core.outcome;

import java.util.Objects;

/**
 * One decline code and how Railguard treats it. The only place a code is classified is
 * {@link DeclineCodes}; the simulator and the live router share that table.
 *
 * @param code        code as reported by the network or PSP
 * @param network     who issues it
 * @param category    business (never retried) or technical (may cascade)
 * @param description plain-language meaning
 */
public record DeclineCode(String code, Network network, Category category, String description) {

    /** Business declines are final for the intent; technical declines may cascade to another PSP. */
    public enum Category {
        BUSINESS,
        TECHNICAL
    }

    /** Issuer of the code. {@code PSP} codes come from the PSP's own gateway and apply to any method. */
    public enum Network {
        UPI,
        CARD,
        NETBANKING,
        PSP
    }

    public DeclineCode {
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(network, "network");
        Objects.requireNonNull(category, "category");
        Objects.requireNonNull(description, "description");
        if (code.isBlank()) {
            throw new IllegalArgumentException("code must not be blank");
        }
    }

    public boolean isBusiness() {
        return category == Category.BUSINESS;
    }

    public boolean isTechnical() {
        return category == Category.TECHNICAL;
    }
}
