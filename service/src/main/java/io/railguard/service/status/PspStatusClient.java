package io.railguard.service.status;

import io.railguard.core.status.StatusCheckResult;

/**
 * Transport to a PSP's status API. Only {@link GateStatusClient}, the client behind the
 * {@link io.railguard.core.status.StatusCheckGate}, may use it (CLAUDE.md rule 4, architecture test).
 */
@FunctionalInterface
public interface PspStatusClient {

    /** Asks {@code psp} for the state of the attempt; blocking. Never throws: failures are {@code UNAVAILABLE}. */
    StatusCheckResult check(String psp, String attemptKey);
}
