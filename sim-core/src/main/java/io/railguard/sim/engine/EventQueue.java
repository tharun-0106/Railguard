package io.railguard.sim.engine;

import java.util.Comparator;
import java.util.PriorityQueue;

/**
 * Timestamped events in firing order: earliest time first, and events at the same time in the order
 * they were scheduled. The insertion sequence makes the order total, so a run never depends on how
 * the heap happens to break ties.
 */
public final class EventQueue {

    /** An action due at {@code timeMillis}; {@code seq} is the order in which it was scheduled. */
    public record Event(long timeMillis, long seq, Runnable action) {}

    private static final Comparator<Event> ORDER =
            Comparator.comparingLong(Event::timeMillis).thenComparingLong(Event::seq);

    private final PriorityQueue<Event> heap = new PriorityQueue<>(1 << 12, ORDER);
    private long nextSeq;

    /** Adds an event and returns it. */
    public Event add(long timeMillis, Runnable action) {
        Event event = new Event(timeMillis, nextSeq++, action);
        heap.add(event);
        return event;
    }

    /** Removes and returns the next event, or {@code null} if empty. */
    public Event poll() {
        return heap.poll();
    }

    /** Time of the next event, or {@link Long#MAX_VALUE} if empty. */
    public long peekTime() {
        Event head = heap.peek();
        return head == null ? Long.MAX_VALUE : head.timeMillis();
    }

    public boolean isEmpty() {
        return heap.isEmpty();
    }

    public int size() {
        return heap.size();
    }
}
