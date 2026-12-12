package io.railguard.core.routing;

import io.railguard.core.payment.PaymentMethod;
import java.util.List;

/**
 * Read-only view of a Beta posterior per (PSP, segment), exactly the one a Thompson-family policy
 * samples from when it routes. The status-check allocator reads it to value information (DESIGN §8.4).
 */
public interface SegmentPosterior {

    /** PSP ids, in the order of the posterior arrays. */
    List<String> psps();

    /**
     * Fills {@code alpha[p]} and {@code beta[p]} with the posterior of every PSP p for payments with
     * {@code method} from payer {@code bank} at {@code nowMillis}; an unknown bank uses the (PSP, method) level.
     */
    void posterior(PaymentMethod method, String bank, long nowMillis, double[] alpha, double[] beta);
}
