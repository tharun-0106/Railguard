package io.railguard.sim.world;

/** Receives router-visible events in simulated-time order. */
@FunctionalInterface
public interface ObservationListener {

    ObservationListener NONE = observation -> {};

    void onObservation(Observation observation);
}
