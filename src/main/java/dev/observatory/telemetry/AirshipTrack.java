package dev.observatory.telemetry;

import dev.observatory.api.AirshipTelemetry;
import dev.observatory.api.AirshipTelemetry.Sample;
import dev.observatory.api.AirshipTelemetry.State;
import dev.observatory.api.AirshipTelemetry.Trajectory;
import dev.observatory.api.AirshipTelemetry.Vector;
import java.util.ArrayDeque;
import java.util.List;
import java.util.UUID;

/** Retains observations on the collector's thread. Only immutable published trajectories may leave that thread. */
public final class AirshipTrack {
    // This only decides where to stop drawing a line. It is not a cap on reported ship motion.
    private static final double MAX_CONNECTED_DISTANCE_SQUARED = 32 * 32;

    private final ArrayDeque<Sample> samples = new ArrayDeque<>();
    private UUID id;
    private String dimension;

    public void update(State state, long sampledAt, long sequence) {
        Sample previous = samples.peekLast();
        if (state.id().equals(id) && previous != null && sequence <= previous.sequence()) return;
        if (!state.id().equals(id) || !state.dimension().equals(dimension)) {
            samples.clear();
            id = state.id();
            dimension = state.dimension();
            previous = null;
        }

        boolean breakBefore = previous == null || sequence != previous.sequence() + 1
                || distanceSquared(previous.position(), state.position()) > MAX_CONNECTED_DISTANCE_SQUARED;
        samples.addLast(new Sample(sampledAt, sequence, state.position(), state.orientation(), breakBefore));
        if (samples.size() > AirshipTelemetry.MAX_TRAJECTORY_SAMPLES) {
            samples.removeFirst();
            Sample first = samples.getFirst();
            if (!first.breakBefore()) {
                samples.removeFirst();
                samples.addFirst(new Sample(first.sampledAt(), first.sequence(), first.position(), first.orientation(), true));
            }
        }
    }

    /** Returns null until the first sample, then a detached, immutable list of retained observations. */
    public Trajectory trajectory() {
        return id == null ? null : new Trajectory(AirshipTelemetry.SCHEMA_VERSION, id, dimension,
                AirshipTelemetry.INTERVAL_TICKS, List.copyOf(samples));
    }

    private static double distanceSquared(Vector a, Vector b) {
        double dx = a.x() - b.x();
        double dy = a.y() - b.y();
        double dz = a.z() - b.z();
        return dx * dx + dy * dy + dz * dz;
    }
}
