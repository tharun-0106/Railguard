package io.railguard.sim.world;

import io.railguard.core.outcome.Outcome;
import io.railguard.core.routing.Decision;
import io.railguard.sim.audit.AuditTrail;
import java.util.ArrayList;
import java.util.List;

/** Test trail that keeps every attempt's start with its ground truth. */
public final class RecordingTrail implements AuditTrail {

    /** One started attempt. */
    public record Started(long time, long attemptId, int psp, int bank, Outcome trueOutcome) {}

    public final List<Started> started = new ArrayList<>();

    @Override
    public void attemptStarted(long time, long attemptId, long intentId, int attemptNumber, int psp, int bank,
            Decision decision, Outcome trueOutcome) {
        started.add(new Started(time, attemptId, psp, bank, trueOutcome));
    }

    @Override
    public void outcomeKnown(long time, long attemptId, Outcome outcome) {}

    @Override
    public void statusCheck(long time, long attemptId, boolean customerInitiated) {}

    @Override
    public void groundTruthRead(long time, String what) {}
}
