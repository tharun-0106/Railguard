package io.railguard.core.payment;

import java.util.Objects;

/**
 * What the router knows about a payment intent when it chooses a PSP: its segment (method, amount
 * band, bank, local hour of day) and amount. Never carries simulator ground truth.
 *
 * @param intentId    payment intent id, unique within a run
 * @param method      payment method
 * @param amountPaise amount in paise, positive
 * @param amountBand  index of the amount band (0 = smallest)
 * @param bank        payer bank id
 * @param hourOfDay   local hour of day, 0–23
 */
public record PaymentContext(
        long intentId, PaymentMethod method, long amountPaise, int amountBand, String bank, int hourOfDay) {

    public PaymentContext {
        Objects.requireNonNull(method, "method");
        Objects.requireNonNull(bank, "bank");
        if (amountPaise <= 0) {
            throw new IllegalArgumentException("amountPaise must be positive: " + amountPaise);
        }
        if (amountBand < 0) {
            throw new IllegalArgumentException("amountBand must be non-negative: " + amountBand);
        }
        if (hourOfDay < 0 || hourOfDay > 23) {
            throw new IllegalArgumentException("hourOfDay must be 0-23: " + hourOfDay);
        }
    }
}
