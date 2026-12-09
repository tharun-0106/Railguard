package io.railguard.core.routing;

import java.util.List;
import java.util.Objects;

/**
 * One routing decision: which PSP an attempt goes to, why, and with what probability under the
 * policy that chose it (DESIGN §9, §12). Off-policy evaluation depends on the propensity.
 *
 * <p>The constructor only rejects nulls. Whether a decision is meaningful (propensity in (0, 1],
 * chosen PSP among the candidates, finite scores) is invariant R7, checked by the simulator's
 * auditor and by live-mode tests, so a faulty policy is reported rather than hidden by an exception.
 *
 * @param policy     name of the policy that decided
 * @param candidates PSPs considered, in the policy's order, with their scores
 * @param chosenPsp  the PSP the attempt goes to
 * @param propensity probability that the policy chooses {@code chosenPsp} in this context
 * @param reason     short human-readable reason, for logs
 */
public record Decision(String policy, List<Candidate> candidates, String chosenPsp, double propensity, String reason) {

    public Decision {
        Objects.requireNonNull(policy, "policy");
        candidates = List.copyOf(Objects.requireNonNull(candidates, "candidates"));
        Objects.requireNonNull(chosenPsp, "chosenPsp");
        Objects.requireNonNull(reason, "reason");
    }

    /** A PSP the policy considered and the score it gave it. */
    public record Candidate(String psp, double score) {
        public Candidate {
            Objects.requireNonNull(psp, "psp");
        }
    }

    /** Whether {@code chosenPsp} is one of the candidates. */
    public boolean chosenIsCandidate() {
        for (Candidate c : candidates) {
            if (c.psp().equals(chosenPsp)) {
                return true;
            }
        }
        return false;
    }
}
