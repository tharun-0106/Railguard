package io.railguard.service.support;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.Executor;

/** Holds tasks until the test runs them, so status-API answers arrive when the test says. */
public final class QueuedExecutor implements Executor {

    private final Deque<Runnable> queue = new ArrayDeque<>();

    @Override
    public synchronized void execute(Runnable task) {
        queue.add(task);
    }

    /** Runs every queued task, including any queued meanwhile. */
    public void runAll() {
        Runnable next;
        while ((next = poll()) != null) {
            next.run();
        }
    }

    /** Drops every queued task (answers lost, e.g. by a restart). */
    public synchronized void clear() {
        queue.clear();
    }

    public synchronized int size() {
        return queue.size();
    }

    private synchronized Runnable poll() {
        return queue.poll();
    }
}
