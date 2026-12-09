package io.railguard.core.time;

/**
 * Runs a task at a later time. The simulator maps it onto its event queue (virtual time); the live
 * service maps it onto a scheduled executor. Router-core components never sleep or read the wall clock.
 */
@FunctionalInterface
public interface Scheduler {

    /** Runs {@code task} at {@code timeMillis}, which must not be in the past. */
    void at(long timeMillis, Runnable task);
}
