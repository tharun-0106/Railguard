package io.railguard.sim.audit;

/** A run broke at least one invariant. The message is the rendered {@link AuditReport}. */
public final class AuditFailedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final transient AuditReport report;

    public AuditFailedException(String context, AuditReport report) {
        super(context + "\n" + report.render());
        this.report = report;
    }

    public AuditReport report() {
        return report;
    }
}
