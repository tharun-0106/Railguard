package io.railguard.sim.audit;

import io.railguard.core.outcome.Outcome;
import io.railguard.core.routing.Decision;

/**
 * What the simulated world reports, step by step, for the auditor to check. Carries simulator ground
 * truth (true outcomes), so it never reaches a router. PSPs and banks are indices into the scenario's
 * lists; attempt and intent ids are the world's sequential ids, starting at 1.
 */
public interface AuditTrail {

    AuditTrail NONE = new AuditTrail() {
        @Override
        public void attemptStarted(long time, long attemptId, long intentId, int attemptNumber, int psp, int bank,
                Decision decision, Outcome trueOutcome) {}

        @Override
        public void outcomeKnown(long time, long attemptId, Outcome outcome) {}

        @Override
        public void statusCheck(long time, long attemptId, boolean customerInitiated) {}

        @Override
        public void groundTruthRead(long time, String what) {}
    };

    /**
     * An attempt was created.
     *
     * @param attemptNumber 1 for the intent's first attempt, 2 for the next, and so on
     * @param decision      the routing decision that sent it to {@code psp}, or null if none was recorded
     * @param trueOutcome   ground truth: the attempt's final outcome
     */
    void attemptStarted(long time, long attemptId, long intentId, int attemptNumber, int psp, int bank,
            Decision decision, Outcome trueOutcome);

    /** The router learned an attempt's final outcome (synchronous response, webhook or status check). */
    void outcomeKnown(long time, long attemptId, Outcome outcome);

    /** The router called the status API for an attempt. */
    void statusCheck(long time, long attemptId, boolean customerInitiated);

    /** Someone read simulator ground truth while the run was in progress. */
    void groundTruthRead(long time, String what);
}
