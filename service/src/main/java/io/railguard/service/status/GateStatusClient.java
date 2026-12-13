package io.railguard.service.status;

import io.railguard.core.status.StatusApiClient;
import io.railguard.core.status.StatusCheckResult;
import java.util.Objects;
import java.util.concurrent.Executor;

/**
 * The {@link StatusApiClient} behind the router's {@link io.railguard.core.status.StatusCheckGate}, and
 * the only class that talks to a PSP status API (CLAUDE.md rule 4, architecture test). The gate calls
 * it inside the router's lock; it has the router record the check, then makes the call off the lock
 * on {@code executor} (virtual threads in the service) and hands the answer back to the router, which
 * learns it as a new observation. Muted, it sends nothing: a restart replays past checks through the
 * gate to rebuild its limits, and those must not reach a PSP again.
 */
public final class GateStatusClient implements StatusApiClient {

    /** A check the router has recorded: its id and where it goes. */
    public record Sent(long checkId, String psp, String attemptKey) {
        public Sent {
            Objects.requireNonNull(psp, "psp");
            Objects.requireNonNull(attemptKey, "attemptKey");
        }
    }

    /** The router side. */
    public interface Host {
        /** Records a check the gate allowed, inside the router's lock. */
        Sent recordCheck(long attemptId, boolean customerInitiated);

        /** The status API answered (or failed); called off the lock. */
        void answered(long checkId, long attemptId, StatusCheckResult result);
    }

    private final Host host;
    private final PspStatusClient transport;
    private final Executor executor;
    private boolean muted;

    public GateStatusClient(Host host, PspStatusClient transport, Executor executor) {
        this.host = Objects.requireNonNull(host, "host");
        this.transport = Objects.requireNonNull(transport, "transport");
        this.executor = Objects.requireNonNull(executor, "executor");
    }

    /** While muted (a restart's replay), checks the gate allows are neither recorded nor sent. */
    public void muted(boolean muted) {
        this.muted = muted;
    }

    @Override
    public void check(long attemptId, boolean customerInitiated) {
        if (muted) {
            return;
        }
        Sent sent = host.recordCheck(attemptId, customerInitiated);
        executor.execute(() -> {
            StatusCheckResult result;
            try {
                result = transport.check(sent.psp(), sent.attemptKey());
            } catch (RuntimeException e) {
                result = StatusCheckResult.UNAVAILABLE;
            }
            host.answered(sent.checkId(), attemptId, result == null ? StatusCheckResult.UNAVAILABLE : result);
        });
    }
}
