package io.railguard.core.routing;

import io.railguard.core.payment.PaymentContext;
import java.util.List;

/**
 * A stationary routing policy's full action distribution: the probability that it routes a payment
 * with this context to each candidate PSP when restricted to exactly those candidates. Off-policy
 * evaluation needs it for every logged context, not only the PSP the logging policy chose
 * (DESIGN §9). Only policies whose choice depends on the context alone (no learning state) can offer
 * it; reading it has no side effects and draws no random numbers.
 */
public interface ActionProbabilities {

    /**
     * @param context    the payment
     * @param candidates the eligible PSPs, in any order; at least one must be known to the policy
     * @return one probability per candidate, same order, summing to 1 (0 for unknown PSPs)
     */
    double[] probabilities(PaymentContext context, List<String> candidates);
}
