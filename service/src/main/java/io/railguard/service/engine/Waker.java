package io.railguard.service.engine;

/**
 * Wakes the router when its next scheduled task is due. The router keeps its own queue of tasks and
 * runs every due one, in time order, before any other work; a waker only makes sure that happens
 * without waiting for the next request.
 */
@FunctionalInterface
public interface Waker {

    /** Calls {@code wake} at or soon after {@code timeMillis} (router clock), on some other thread. */
    void wakeAt(long timeMillis, Runnable wake);
}
