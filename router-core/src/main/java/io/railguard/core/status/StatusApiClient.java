package io.railguard.core.status;

/**
 * The status API of a PSP or bank. Only {@link StatusCheckGate} may call it (CLAUDE.md rule 4,
 * enforced by an architecture test); everything else asks the gate.
 */
@FunctionalInterface
public interface StatusApiClient {

    /** Sends one status check. The answer arrives asynchronously, through the caller's observation path. */
    void check(long attemptId, boolean customerInitiated);
}
