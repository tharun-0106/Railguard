package io.railguard.sim.audit;

/** The run invariants of DESIGN §5. One violation fails the run. */
public enum Invariant {
    R1("A business decline is never retried or cascaded"),
    R2("No new attempt before the previous one is known to have definitely failed (technical decline)"),
    R3("At most one successful charge per payment intent"),
    R4("Status checks obey NPCI limits: minimum delay, checks per attempt per window, peak-hour cap"),
    R5("Per-bank status-call rate within its token-bucket budget"),
    R6("Same seed + scenario + policy gives an identical results hash"),
    R7("Every decision records policy, candidate scores, chosen PSP and propensity > 0"),
    R8("Policies never read simulator ground truth");

    private final String description;

    Invariant(String description) {
        this.description = description;
    }

    public String description() {
        return description;
    }
}
