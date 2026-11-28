package dev.observatory.api;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Immutable, loader-neutral observations of loaded Aeronautics sub-levels in parent-world coordinates. */
public final class AirshipTelemetry {
    public static final int SCHEMA_VERSION = 1;
    /** Nominal time between captures, in server ticks. */
    public static final int INTERVAL_TICKS = 4;
    /** The last minute of captures at the normal tick rate. */
    public static final int MAX_TRAJECTORY_SAMPLES = 300;

    private AirshipTelemetry() {}

    /** A world position in blocks or a velocity in the units of its containing field. */
    public record Vector(double x, double y, double z) {
        public Vector {
            requireFinite(x);
            requireFinite(y);
            requireFinite(z);
        }
    }

    /** Quaternion mapping local axes into parent-world axes, in x, y, z, w order. */
    public record Orientation(double x, double y, double z, double w) {
        public Orientation {
            requireFinite(x);
            requireFinite(y);
            requireFinite(z);
            requireFinite(w);
        }
    }

    /**
     * A loaded sub-level's physics pivot and motion. Orientation, heading and both velocity fields may
     * be null when those observations are unavailable. Heading follows Minecraft yaw (south at zero).
     */
    public record State(UUID id, String dimension, String name, Vector position, Orientation orientation,
            Double headingDegrees, Vector linearVelocity, Vector angularVelocity) {
        public State {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(dimension, "dimension");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(position, "position");
            if (headingDegrees != null) requireFinite(headingDegrees);
        }
    }

    /**
     * One capture of the currently loaded ships. {@code sampledAt} is Unix epoch milliseconds and
     * {@code sequence} identifies its order within the current server session.
     */
    public record Snapshot(int schemaVersion, long sampledAt, long sequence, int intervalTicks, String availability,
            boolean truncated, List<State> airships) {
        public Snapshot {
            Objects.requireNonNull(availability, "availability");
            airships = List.copyOf(airships);
        }
    }

    /**
     * One observed position and optional orientation. Breaks mark the start of an observed segment;
     * viewers should draw a line only when a predecessor exists and {@code breakBefore} is false.
     */
    public record Sample(long sampledAt, long sequence, Vector position, Orientation orientation, boolean breakBefore) {
        public Sample { Objects.requireNonNull(position, "position"); }
    }

    /** Bounded, oldest-first history for one loaded ship in one parent dimension. */
    public record Trajectory(int schemaVersion, UUID id, String dimension, int intervalTicks, List<Sample> samples) {
        public Trajectory {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(dimension, "dimension");
            samples = List.copyOf(samples);
        }
    }

    private static void requireFinite(double value) {
        if (!Double.isFinite(value)) throw new IllegalArgumentException("Airship telemetry must be finite");
    }
}
