package io.railguard.core.health;

/** Receives every health transition of a detector, in time order. */
@FunctionalInterface
public interface HealthListener {

    HealthListener NONE = t -> {};

    void onTransition(HealthTransition transition);
}
